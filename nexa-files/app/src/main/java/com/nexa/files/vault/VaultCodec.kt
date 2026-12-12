package com.nexa.files.vault

import java.io.*
import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Nexa Vault container format ("NXV1") - pure JVM code so it can be unit-tested without a device.
 *
 *  offset 0   : "NXV1"                 magic
 *  offset 4   : version (1 byte)
 *  offset 5   : chunk size (u32 BE)    plaintext bytes per chunk
 *  offset 9   : file salt (16 bytes)   random per file, input to HKDF
 *  offset 25  : meta slot A (2560 bytes)  \ two alternating slots, each:
 *  offset 2585: meta slot B (2560 bytes)  / counter u32 | ctLen u16 | AES-GCM ciphertext+tag | zero padding
 *  offset 5145: data chunks            each = AES-256-GCM(chunk) || 16-byte tag
 *
 * Keys:   fileKey = HKDF-SHA256(masterKey, salt = fileSalt, info = "nexa-vault-file-v1")  (unique per file)
 * Nonces: 96-bit = [type(1) 0 0 0 | counter u64 BE]. type 0 = data chunk (counter = chunk index),
 *         type 1 = metadata (counter = metadata version). A (key, nonce) pair is therefore never reused:
 *         every file has its own key, chunk indexes are unique, and every metadata rewrite increments its counter.
 * AAD:    data chunks authenticate a "final chunk" flag (detects truncation / appended data / reordering,
 *         because the index is bound through the nonce). Metadata authenticates the 25-byte header prefix.
 */
object VaultCodec {
    const val CHUNK = 64 * 1024
    const val TAG = 16
    const val HEADER = 25
    const val SLOT = 2560
    const val DATA_OFF = HEADER + 2 * SLOT
    private val MAGIC = byteArrayOf('N'.code.toByte(), 'X'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
    private const val VERSION: Byte = 1

    enum class Kind { BAD_FORMAT, TAMPERED }
    class FormatException(val kind: Kind, msg: String) : IOException(msg)

    class Meta(
        val name: String, val folder: String, val mime: String,
        val size: Long, val addedAt: Long, val origPath: String
    ) {
        fun copy(name: String = this.name, folder: String = this.folder) = Meta(name, folder, mime, size, addedAt, origPath)
    }

    class EncResult(val plainSize: Long, val sha256: ByteArray)

    // ------------------------------------------------------------- primitives
    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(data)
    }

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String): ByteArray {
        val prk = hmac(salt, ikm)
        return hmac(prk, info.toByteArray(Charsets.UTF_8) + byteArrayOf(1))
    }

    fun fileKey(master: ByteArray, salt: ByteArray): ByteArray = hkdf(master, salt, "nexa-vault-file-v1")

    fun nonce(type: Int, counter: Long): ByteArray {
        val n = ByteArray(12)
        n[0] = type.toByte()
        for (i in 0 until 8) n[4 + i] = (counter ushr (56 - 8 * i)).toByte()
        return n
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c
    }

    fun gcmEncrypt(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray, off: Int = 0, len: Int = plain.size): ByteArray =
        cipher(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plain, off, len)

    /** @throws AEADBadTagException on wrong key / tampering */
    fun gcmDecrypt(key: ByteArray, nonce: ByteArray, aad: ByteArray, ct: ByteArray, off: Int = 0, len: Int = ct.size): ByteArray =
        cipher(Cipher.DECRYPT_MODE, key, nonce, aad).doFinal(ct, off, len)

    // ----------------------------------------------------------------- meta
    private fun metaBytes(m: Meta): ByteArray {
        val bo = ByteArrayOutputStream()
        DataOutputStream(bo).use {
            it.writeByte(1)
            it.writeUTF(m.name); it.writeUTF(m.folder); it.writeUTF(m.mime)
            it.writeLong(m.size); it.writeLong(m.addedAt); it.writeUTF(m.origPath)
        }
        return bo.toByteArray()
    }

    private fun parseMeta(b: ByteArray): Meta {
        DataInputStream(ByteArrayInputStream(b)).use {
            val v = it.readByte().toInt()
            if (v != 1) throw FormatException(Kind.BAD_FORMAT, "meta version")
            return Meta(it.readUTF(), it.readUTF(), it.readUTF(), it.readLong(), it.readLong(), it.readUTF())
        }
    }

    private fun writeMeta(raf: RandomAccessFile, key: ByteArray, headerPrefix: ByteArray, counter: Int, m: Meta) {
        val pt = metaBytes(m)
        val ct = gcmEncrypt(key, nonce(1, counter.toLong()), headerPrefix, pt)
        if (ct.size + 6 > SLOT) throw IOException("metadata too large")
        val slot = ByteArray(SLOT)
        slot[0] = (counter ushr 24).toByte(); slot[1] = (counter ushr 16).toByte(); slot[2] = (counter ushr 8).toByte(); slot[3] = counter.toByte()
        slot[4] = (ct.size ushr 8).toByte(); slot[5] = ct.size.toByte()
        System.arraycopy(ct, 0, slot, 6, ct.size)
        raf.seek((HEADER + (counter and 1) * SLOT).toLong())
        raf.write(slot)
    }

    /** Returns (meta, counter) of the newest slot that authenticates. */
    private fun readMeta(raf: RandomAccessFile, key: ByteArray, headerPrefix: ByteArray): Pair<Meta, Int> {
        var best: Pair<Meta, Int>? = null
        for (s in 0..1) {
            val slot = ByteArray(SLOT)
            raf.seek((HEADER + s * SLOT).toLong())
            raf.readFully(slot)
            val counter = ((slot[0].toInt() and 255) shl 24) or ((slot[1].toInt() and 255) shl 16) or ((slot[2].toInt() and 255) shl 8) or (slot[3].toInt() and 255)
            if (counter == 0) continue
            val len = ((slot[4].toInt() and 255) shl 8) or (slot[5].toInt() and 255)
            if (len < TAG || len + 6 > SLOT) continue
            try {
                val pt = gcmDecrypt(key, nonce(1, counter.toLong()), headerPrefix, slot, 6, len)
                val m = parseMeta(pt)
                if (best == null || counter > best.second) best = m to counter
            } catch (e: AEADBadTagException) {
            } catch (e: FormatException) {
            }
        }
        return best ?: throw FormatException(Kind.TAMPERED, "no valid metadata (wrong key or tampered)")
    }

    // -------------------------------------------------------------- encrypt
    /**
     * Streams [input] into a new container [out]. Never holds more than two chunks in memory.
     * [rng] supplies the per-file salt (SecureRandom in production).
     */
    fun encrypt(
        master: ByteArray, input: InputStream, meta: Meta, out: File, rng: java.security.SecureRandom,
        progress: (Long) -> Unit = {}, cancelled: () -> Boolean = { false }
    ): EncResult {
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        val key = fileKey(master, salt)
        val prefix = ByteArray(HEADER)
        System.arraycopy(MAGIC, 0, prefix, 0, 4)
        prefix[4] = VERSION
        prefix[5] = (CHUNK ushr 24).toByte(); prefix[6] = (CHUNK ushr 16).toByte(); prefix[7] = (CHUNK ushr 8).toByte(); prefix[8] = CHUNK.toByte()
        System.arraycopy(salt, 0, prefix, 9, 16)
        val sha = MessageDigest.getInstance("SHA-256")
        var total = 0L
        RandomAccessFile(out, "rw").use { raf ->
            raf.setLength(0)
            raf.write(prefix)
            raf.write(ByteArray(2 * SLOT))
            var cur = ByteArray(CHUNK)
            var next = ByteArray(CHUNK)
            var curLen = fill(input, cur)
            var idx = 0L
            while (true) {
                if (cancelled()) throw InterruptedIOException("cancelled")
                val nextLen = if (curLen == CHUNK) fill(input, next) else 0
                val last = nextLen == 0
                sha.update(cur, 0, curLen)
                total += curLen
                val ct = gcmEncrypt(key, nonce(0, idx), byteArrayOf(if (last) 1 else 0), cur, 0, curLen)
                raf.write(ct)
                progress(total)
                if (last) break
                val t = cur; cur = next; next = t
                curLen = nextLen
                idx++
            }
            writeMeta(raf, key, prefix, 1, Meta(meta.name, meta.folder, meta.mime, total, meta.addedAt, meta.origPath))
            raf.fd.sync()
        }
        java.util.Arrays.fill(key, 0)
        return EncResult(total, sha.digest())
    }

    private fun fill(i: InputStream, b: ByteArray): Int {
        var n = 0
        while (n < b.size) {
            val r = i.read(b, n, b.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    /** Rewrites metadata only (rename / move to folder). Uses the alternate slot, so a crash never corrupts the file. */
    fun rewriteMeta(master: ByteArray, file: File, change: (Meta) -> Meta) {
        RandomAccessFile(file, "rw").use { raf ->
            val prefix = ByteArray(HEADER)
            raf.seek(0); raf.readFully(prefix)
            val key = fileKey(master, prefix.copyOfRange(9, 25))
            val (m, counter) = readMeta(raf, key, prefix)
            writeMeta(raf, key, prefix, counter + 1, change(m))
            raf.fd.sync()
            java.util.Arrays.fill(key, 0)
        }
    }

    // --------------------------------------------------------------- reader
    /** Random-access, authenticated reader. Thread-safe. */
    class Reader private constructor(
        private val file: File,
        private val raf: RandomAccessFile,
        private val key: ByteArray,
        val meta: Meta,
        val metaCounter: Int,
        val plainSize: Long,
        private val chunkCount: Long
    ) : Closeable {
        private var cachedIdx = -1L
        private var cached = ByteArray(0)

        companion object {
            fun open(file: File, master: ByteArray): Reader {
                val raf = RandomAccessFile(file, "r")
                try {
                    val prefix = ByteArray(HEADER)
                    if (raf.length() < DATA_OFF + TAG) throw FormatException(Kind.BAD_FORMAT, "too short")
                    raf.seek(0); raf.readFully(prefix)
                    if (!prefix.copyOfRange(0, 4).contentEquals(MAGIC) || prefix[4] != VERSION) throw FormatException(Kind.BAD_FORMAT, "bad magic")
                    val cs = ((prefix[5].toInt() and 255) shl 24) or ((prefix[6].toInt() and 255) shl 16) or ((prefix[7].toInt() and 255) shl 8) or (prefix[8].toInt() and 255)
                    if (cs != CHUNK) throw FormatException(Kind.BAD_FORMAT, "chunk size")
                    val key = fileKey(master, prefix.copyOfRange(9, 25))
                    val (m, c) = readMeta(raf, key, prefix)
                    val encLen = raf.length() - DATA_OFF
                    val full = (CHUNK + TAG).toLong()
                    val count = (encLen + full - 1) / full
                    val lastEnc = encLen - (count - 1) * full
                    if (lastEnc < TAG) throw FormatException(Kind.BAD_FORMAT, "bad tail")
                    return Reader(file, raf, key, m, c, (count - 1) * CHUNK + (lastEnc - TAG), count)
                } catch (e: Throwable) {
                    raf.close(); throw e
                }
            }
        }

        @Synchronized
        private fun chunk(idx: Long): ByteArray {
            if (idx == cachedIdx) return cached
            val full = (CHUNK + TAG).toLong()
            val start = DATA_OFF + idx * full
            val len = minOf(full, raf.length() - start).toInt()
            val buf = ByteArray(len)
            raf.seek(start); raf.readFully(buf)
            val last = idx == chunkCount - 1
            try {
                cached = gcmDecrypt(key, nonce(0, idx), byteArrayOf(if (last) 1 else 0), buf)
            } catch (e: AEADBadTagException) {
                throw FormatException(Kind.TAMPERED, "chunk $idx failed authentication")
            }
            cachedIdx = idx
            return cached
        }

        /** Reads up to [len] plaintext bytes at [pos]; returns -1 at end. */
        fun readAt(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
            if (pos >= plainSize) return -1
            var done = 0
            var p = pos
            while (done < len && p < plainSize) {
                val c = chunk(p / CHUNK)
                val inChunk = (p % CHUNK).toInt()
                val n = minOf(len - done, c.size - inChunk)
                System.arraycopy(c, inChunk, dst, off + done, n)
                done += n; p += n
            }
            return done
        }

        fun stream(): InputStream = object : InputStream() {
            var pos = 0L
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val r = readAt(pos, b, off, len)
                if (r > 0) pos += r
                return r
            }
            override fun available(): Int = (plainSize - pos).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

        /** Decrypts everything, authenticating every chunk; returns SHA-256 of the plaintext. */
        fun verify(): ByteArray {
            val sha = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(CHUNK)
            var pos = 0L
            while (true) {
                val r = readAt(pos, buf, 0, buf.size)
                if (r <= 0) break
                sha.update(buf, 0, r); pos += r
            }
            if (pos != plainSize) throw FormatException(Kind.TAMPERED, "length mismatch")
            return sha.digest()
        }

        fun encryptedSize(): Long = file.length()

        override fun close() {
            raf.close()
            java.util.Arrays.fill(key, 0)
            cached = ByteArray(0)
        }
    }
}
