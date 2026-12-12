package com.nexa.files.vault

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.lifecycle.MutableLiveData
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import com.nexa.files.App
import java.io.*
import java.nio.CharBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class VaultException(val kind: Kind, message: String? = null, val waitSeconds: Long = 0) : Exception(message) {
    enum class Kind { WRONG_PASSWORD, LOCKED_OUT, KEYSTORE_LOST, TAMPERED, LOCKED, NOT_FOUND, IO }
}

data class VaultEntry(
    val id: String,
    val meta: VaultCodec.Meta?,   // null = metadata failed authentication (corrupted / tampered)
    val encSize: Long,
    val plainSize: Long
) {
    val name: String get() = meta?.name ?: "⚠ $id"
    val folder: String get() = meta?.folder ?: ""
    val corrupted: Boolean get() = meta == null
}

/** Android Keystore wrapping key: protects the on-disk key ring so it is useless off-device. */
object KeystoreWrap {
    private const val ALIAS = "nexa_vault_wrap_v1"
    private const val BIO_ALIAS = "nexa_vault_bio_v1"

    private fun ks(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun wrapKey(): SecretKey {
        val s = ks()
        (s.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return g.generateKey()
    }

    fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrapKey())          // IV is generated randomly by the Keystore
        val iv = c.iv
        return iv + c.doFinal(plain)
    }

    fun decrypt(blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, blob, 0, 12))
        return c.doFinal(blob, 12, blob.size - 12)
    }

    // ---- biometric-bound key (needs a fresh fingerprint/face authentication for every use)
    private fun bioKey(create: Boolean): SecretKey? {
        val s = ks()
        (s.getKey(BIO_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val b = KeyGenParameterSpec.Builder(BIO_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        else {
            @Suppress("DEPRECATION")
            b.setUserAuthenticationValidityDurationSeconds(-1)
        }
        g.init(b.build())
        return g.generateKey()
    }

    fun bioEncryptCipher(): Cipher {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, bioKey(true)!!)
        return c
    }

    fun bioDecryptCipher(iv: ByteArray): Cipher? {
        val k = bioKey(false) ?: return null
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, iv))
        } catch (e: KeyPermanentlyInvalidatedException) {
            deleteBioKey(); return null
        }
        return c
    }

    fun deleteBioKey() { try { ks().deleteEntry(BIO_ALIAS) } catch (e: Exception) { } }
}

/**
 * Nexa Private Vault. Key hierarchy:
 *
 *   password --Argon2id(salt, t=3, m=64MiB, p=2)--> KEK (256 bit)
 *   masterKey (256 bit, SecureRandom) --AES-256-GCM(KEK)--> wrapped master          (password layer)
 *   key ring (params + salt + wrapped master) --AES-256-GCM(Android Keystore key)--> keyring.bin   (device layer)
 *   per-file key = HKDF-SHA256(masterKey, fileSalt)  -> see [VaultCodec]
 *   optional: masterKey --AES-GCM(biometric-bound Keystore key)--> bio.bin
 *
 * The password is never stored. The master key only lives in RAM while the vault is unlocked.
 */
object Vault {
    private const val T_COST = 3
    private const val M_COST_KIB = 65536
    private const val PARALLELISM = 2
    private val AAD_MASTER = "nexa-master-v1".toByteArray()
    private val rng = SecureRandom()

    @Volatile private var master: ByteArray? = null
    private var entries: List<VaultEntry> = emptyList()

    /** true while unlocked; observed by the vault screens so they close the moment the vault locks. */
    val unlocked = MutableLiveData(false)

    /** Set while a system picker / dialog is shown so leaving the app does not auto-lock. */
    @Volatile var suppressAutoLock = false

    private val ctx: Context get() = App.instance
    private val root: File get() = File(ctx.filesDir, "vault").also { it.mkdirs() }
    private val dataDir: File get() = File(root, "data").also { it.mkdirs() }
    private val keyring: File get() = File(root, "keyring.bin")
    private val bioFile: File get() = File(root, "bio.bin")
    private val tmpDir: File get() = File(ctx.noBackupFilesDir, "vtmp").also { it.mkdirs() }
    private val sp get() = ctx.getSharedPreferences("vault_state", Context.MODE_PRIVATE)

    fun exists() = keyring.exists()
    fun isUnlocked() = master != null
    fun hasBiometric() = bioFile.exists()

    private fun key(): ByteArray = master ?: throw VaultException(VaultException.Kind.LOCKED)

    // ------------------------------------------------------------ key ring
    private fun toBytes(pw: CharArray): ByteArray {
        val bb = Charsets.UTF_8.encode(CharBuffer.wrap(pw))
        val out = ByteArray(bb.remaining()); bb.get(out)
        if (bb.hasArray()) java.util.Arrays.fill(bb.array(), 0)
        return out
    }

    private fun kdf(pw: CharArray, salt: ByteArray, t: Int, m: Int, p: Int): ByteArray {
        val pb = toBytes(pw)
        try {
            return Argon2Kt().hash(Argon2Mode.ARGON2_ID, pb, salt, t, m, p, 32).rawHashAsByteArray()
        } finally { java.util.Arrays.fill(pb, 0) }
    }

    private class Ring(val t: Int, val m: Int, val p: Int, val salt: ByteArray, val nonce: ByteArray, val wrapped: ByteArray)

    private fun serialize(r: Ring): ByteArray {
        val bo = ByteArrayOutputStream()
        DataOutputStream(bo).use {
            it.write("NXK1".toByteArray()); it.writeByte(r.t); it.writeInt(r.m); it.writeByte(r.p)
            it.write(r.salt); it.write(r.nonce); it.writeShort(r.wrapped.size); it.write(r.wrapped)
        }
        return bo.toByteArray()
    }

    private fun parse(b: ByteArray): Ring = DataInputStream(ByteArrayInputStream(b)).use {
        val magic = ByteArray(4); it.readFully(magic)
        if (String(magic) != "NXK1") throw VaultException(VaultException.Kind.TAMPERED, "key ring format")
        val t = it.readUnsignedByte(); val m = it.readInt(); val p = it.readUnsignedByte()
        val salt = ByteArray(16); it.readFully(salt)
        val nonce = ByteArray(12); it.readFully(nonce)
        val wrapped = ByteArray(it.readUnsignedShort()); it.readFully(wrapped)
        Ring(t, m, p, salt, nonce, wrapped)
    }

    private fun writeAtomic(target: File, data: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { it.write(data); it.fd.sync() }
        if (!tmp.renameTo(target)) { target.delete(); if (!tmp.renameTo(target)) throw IOException("atomic write failed") }
    }

    private fun readRing(): Ring {
        val blob = try { keyring.readBytes() } catch (e: IOException) { throw VaultException(VaultException.Kind.IO, e.message) }
        val plain = try { KeystoreWrap.decrypt(blob) } catch (e: Exception) {
            throw VaultException(VaultException.Kind.KEYSTORE_LOST, "Keystore key unavailable")
        }
        return parse(plain)
    }

    private fun wrapMaster(masterKey: ByteArray, pw: CharArray) {
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        val nonce = ByteArray(12).also { rng.nextBytes(it) }
        val kek = kdf(pw, salt, T_COST, M_COST_KIB, PARALLELISM)
        val wrapped = VaultCodec.gcmEncrypt(kek, nonce, AAD_MASTER, masterKey)
        java.util.Arrays.fill(kek, 0)
        val plain = serialize(Ring(T_COST, M_COST_KIB, PARALLELISM, salt, nonce, wrapped))
        writeAtomic(keyring, KeystoreWrap.encrypt(plain))
    }

    // ------------------------------------------------------------ lifecycle
    fun create(pw: CharArray) {
        check(!exists()) { "vault exists" }
        val m = ByteArray(32).also { rng.nextBytes(it) }
        root; dataDir
        wrapMaster(m, pw)
        master = m
        sp.edit().clear().apply()
        refresh()
        unlocked.postValue(true)
    }

    private fun throttle() {
        val until = sp.getLong("until", 0)
        val now = System.currentTimeMillis()
        if (until > now) throw VaultException(VaultException.Kind.LOCKED_OUT, null, (until - now + 999) / 1000)
    }

    private fun failed() {
        val n = sp.getInt("fails", 0) + 1
        val wait = if (n < 5) 0L else minOf(30L shl (n - 5).coerceAtMost(7), 3600L)
        sp.edit().putInt("fails", n).putLong("until", if (wait > 0) System.currentTimeMillis() + wait * 1000 else 0).apply()
    }

    /** Verifies the password (AES-GCM tag of the wrapped master key) and unlocks. */
    fun unlock(pw: CharArray) {
        throttle()
        val r = readRing()
        val kek = kdf(pw, r.salt, r.t, r.m, r.p)
        val m = try {
            VaultCodec.gcmDecrypt(kek, r.nonce, AAD_MASTER, r.wrapped)
        } catch (e: AEADBadTagException) {
            failed(); throw VaultException(VaultException.Kind.WRONG_PASSWORD)
        } finally { java.util.Arrays.fill(kek, 0) }
        sp.edit().putInt("fails", 0).putLong("until", 0).apply()
        master = m
        refresh()
        purgeTemp()
        unlocked.postValue(true)
    }

    fun lock() {
        master?.let { java.util.Arrays.fill(it, 0) }
        master = null
        entries = emptyList()
        purgeTemp()
        unlocked.postValue(false)
    }

    fun changePassword(old: CharArray, new: CharArray) {
        val m = key()
        val r = readRing()
        val kek = kdf(old, r.salt, r.t, r.m, r.p)
        try { VaultCodec.gcmDecrypt(kek, r.nonce, AAD_MASTER, r.wrapped) }
        catch (e: AEADBadTagException) { throw VaultException(VaultException.Kind.WRONG_PASSWORD) }
        finally { java.util.Arrays.fill(kek, 0) }
        wrapMaster(m, new)    // fresh random salt + nonce
    }

    /** Irreversibly deletes the vault and every encrypted file (used when the password is forgotten). */
    fun reset() {
        lock()
        root.deleteRecursively()
        KeystoreWrap.deleteBioKey()
        try { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("nexa_vault_wrap_v1") } catch (e: Exception) { }
        sp.edit().clear().apply()
    }

    // ------------------------------------------------------------ biometric
    fun bioReadIv(): ByteArray? = if (bioFile.exists()) bioFile.readBytes().copyOfRange(0, 12) else null

    /** [c] is the cipher authorised by BiometricPrompt (ENCRYPT). */
    fun bioEnable(c: Cipher) {
        val ct = c.doFinal(key())
        writeAtomic(bioFile, c.iv + ct)
    }

    fun bioDisable() { bioFile.delete(); KeystoreWrap.deleteBioKey() }

    /** [c] is the cipher authorised by BiometricPrompt (DECRYPT with the stored IV). */
    fun bioUnlock(c: Cipher) {
        throttle()
        val blob = bioFile.readBytes()
        val m = try { c.doFinal(blob, 12, blob.size - 12) } catch (e: Exception) { throw VaultException(VaultException.Kind.TAMPERED) }
        master = m
        refresh()
        purgeTemp()
        unlocked.postValue(true)
    }

    // --------------------------------------------------------------- index
    fun list(): List<VaultEntry> = entries

    fun refresh() {
        val m = key()
        val out = ArrayList<VaultEntry>()
        dataDir.listFiles { f -> f.name.endsWith(".nxv") }?.forEach { f ->
            val id = f.name.removeSuffix(".nxv")
            try {
                VaultCodec.Reader.open(f, m).use { out.add(VaultEntry(id, it.meta, f.length(), it.plainSize)) }
            } catch (e: VaultCodec.FormatException) {
                out.add(VaultEntry(id, null, f.length(), 0))
            } catch (e: IOException) {
                out.add(VaultEntry(id, null, f.length(), 0))
            }
        }
        // leftovers of an interrupted encryption are incomplete and never listed; remove them
        dataDir.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
        entries = out.sortedBy { it.name.lowercase() }
    }

    fun entry(id: String) = entries.firstOrNull { it.id == id }

    private fun file(id: String) = File(dataDir, "$id.nxv")

    fun usedBytes(): Long = entries.sumOf { it.encSize }

    // ----------------------------------------------------------- operations
    /**
     * Encrypts [input] into the vault. The container is written to a temp file, fully re-read and
     * authenticated (SHA-256 of the decrypted data must equal the source), and only then renamed
     * into place. The caller deletes the original afterwards - never before.
     */
    fun add(
        input: InputStream, name: String, mime: String, folder: String, origPath: String,
        progress: (Long) -> Unit = {}, cancelled: () -> Boolean = { false }
    ): VaultEntry {
        val m = key()
        val id = UUID.randomUUID().toString()
        val tmp = File(dataDir, "$id.tmp")
        val fin = file(id)
        try {
            val meta = VaultCodec.Meta(name.take(200), folder, mime, 0, System.currentTimeMillis(), origPath.take(600))
            val res = VaultCodec.encrypt(m, input, meta, tmp, rng, progress, cancelled)
            VaultCodec.Reader.open(tmp, m).use { r ->
                if (r.plainSize != res.plainSize || !r.verify().contentEquals(res.sha256))
                    throw VaultException(VaultException.Kind.TAMPERED, "verification failed")
            }
            if (!tmp.renameTo(fin)) throw IOException("rename failed")
        } catch (e: Throwable) {
            tmp.delete(); fin.delete()
            throw e
        }
        refresh()
        return entry(id)!!
    }

    fun reader(id: String): VaultCodec.Reader {
        val f = file(id)
        if (!f.exists()) throw VaultException(VaultException.Kind.NOT_FOUND)
        return try { VaultCodec.Reader.open(f, key()) }
        catch (e: VaultCodec.FormatException) { throw VaultException(VaultException.Kind.TAMPERED, e.message) }
    }

    fun rename(id: String, newName: String) {
        VaultCodec.rewriteMeta(key(), file(id)) { it.copy(name = newName.trim().take(200)) }
        refresh()
    }

    fun moveToFolder(id: String, folder: String) {
        VaultCodec.rewriteMeta(key(), file(id)) { it.copy(folder = folder.trim('/').take(300)) }
        refresh()
    }

    fun delete(id: String) {
        file(id).delete()
        refresh()
    }

    /** Decrypts to [out] (restore / export). Every chunk is authenticated; tampering throws. */
    fun export(id: String, out: OutputStream, progress: (Long) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        try {
            reader(id).use { r ->
                val buf = ByteArray(VaultCodec.CHUNK)
                var pos = 0L
                while (true) {
                    if (cancelled()) throw InterruptedIOException("cancelled")
                    val n = r.readAt(pos, buf, 0, buf.size)
                    if (n <= 0) break
                    out.write(buf, 0, n); pos += n; progress(pos)
                }
            }
        } catch (e: VaultCodec.FormatException) { throw VaultException(VaultException.Kind.TAMPERED, e.message) }
    }

    // ------------------------------------------------------------ temp files
    /** Private temp file (not in the shared cache); always removed by [wipe], on lock and at start. */
    fun newTemp(suffix: String): File = File(tmpDir, UUID.randomUUID().toString() + suffix)

    fun wipe(f: File) {
        try {
            if (f.exists()) {
                RandomAccessFile(f, "rw").use { r ->
                    val z = ByteArray(8192); var left = r.length()
                    r.seek(0)
                    while (left > 0) { val n = minOf(left, z.size.toLong()).toInt(); r.write(z, 0, n); left -= n }
                    r.fd.sync()
                }
            }
        } catch (e: Exception) { }
        f.delete()
    }

    fun purgeTemp() { tmpDir.listFiles()?.forEach { wipe(it) } }
}
