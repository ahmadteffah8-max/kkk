package com.nexa.files

import com.nexa.files.vault.VaultCodec
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.*
import java.security.SecureRandom

/** Pure-JVM tests of the vault container format (AES-256-GCM chunks, per-file keys, nonce layout, tamper detection). */
class VaultCodecTest {
    private val rng = SecureRandom()
    private val master = ByteArray(32).also { rng.nextBytes(it) }
    private lateinit var dir: File

    @Before fun setUp() { dir = java.nio.file.Files.createTempDirectory("nxv").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun meta() = VaultCodec.Meta("a.bin", "f", "application/octet-stream", 0, 1L, "/x")
    private fun enc(data: ByteArray, name: String = "t"): File {
        val f = File(dir, "$name.nxv")
        VaultCodec.encrypt(master, ByteArrayInputStream(data), meta(), f, rng)
        return f
    }
    private fun readAll(f: File, key: ByteArray = master) = VaultCodec.Reader.open(f, key).use { it.stream().readBytes() }
    private fun flip(f: File, pos: Long) = RandomAccessFile(f, "rw").use { r -> r.seek(pos); val b = r.read(); r.seek(pos); r.write(b xor 1) }
    private fun detects(f: File): Boolean = try { VaultCodec.Reader.open(f, master).use { it.verify() }; false } catch (e: IOException) { true }

    @Test fun roundTripAroundChunkBoundaries() {
        for (n in listOf(0, 1, 100, VaultCodec.CHUNK - 1, VaultCodec.CHUNK, VaultCodec.CHUNK + 1, 3 * VaultCodec.CHUNK + 17)) {
            val d = ByteArray(n).also { rng.nextBytes(it) }
            val f = enc(d)
            assertArrayEquals("size $n", d, readAll(f))
        }
    }

    @Test fun randomAccessAcrossChunks() {
        val d = ByteArray(300_000).also { rng.nextBytes(it) }
        VaultCodec.Reader.open(enc(d), master).use { r ->
            val buf = ByteArray(5000)
            assertEquals(5000, r.readAt(131000, buf, 0, 5000))
            assertArrayEquals(d.copyOfRange(131000, 136000), buf)
            assertEquals(-1, r.readAt(300_000, buf, 0, 10))
        }
    }

    @Test fun wrongKeyIsRejected() {
        val f = enc(ByteArray(1000))
        val wrong = ByteArray(32).also { rng.nextBytes(it) }
        try { VaultCodec.Reader.open(f, wrong).close(); fail("opened with wrong key") } catch (e: VaultCodec.FormatException) { }
    }

    @Test fun metadataRenameUsesAlternatingSlots() {
        val f = enc(ByteArray(10))
        VaultCodec.rewriteMeta(master, f) { it.copy(name = "renamed.txt", folder = "x/y") }
        VaultCodec.Reader.open(f, master).use { assertEquals("renamed.txt", it.meta.name); assertEquals(2, it.metaCounter) }
        VaultCodec.rewriteMeta(master, f) { it.copy(name = "again") }
        VaultCodec.Reader.open(f, master).use { assertEquals("again", it.meta.name); assertEquals(3, it.metaCounter) }
    }

    @Test fun singleByteTamperIsDetectedEverywhere() {
        val f = enc(ByteArray(2 * VaultCodec.CHUNK + 500).also { rng.nextBytes(it) })
        val len = f.length()
        val positions = listOf(1L, 12L, (VaultCodec.HEADER + VaultCodec.SLOT + 10).toLong(), VaultCodec.DATA_OFF + 5L,
            VaultCodec.DATA_OFF + VaultCodec.CHUNK + 100L, len - 20, len - 1)
        for (p in positions) {
            val c = File(dir, "tamper.nxv"); f.copyTo(c, true); flip(c, p)
            assertTrue("tamper at $p not detected", detects(c))
        }
    }

    @Test fun truncationAppendAndReorderAreDetected() {
        val f = enc(ByteArray(3 * VaultCodec.CHUNK).also { rng.nextBytes(it) })
        val full = VaultCodec.CHUNK + VaultCodec.TAG
        val cut = File(dir, "cut.nxv"); f.copyTo(cut, true)
        RandomAccessFile(cut, "rw").use { it.setLength(it.length() - full) }
        assertTrue(detects(cut))
        val app = File(dir, "app.nxv"); f.copyTo(app, true)
        FileOutputStream(app, true).use { it.write(ByteArray(100)) }
        assertTrue(detects(app))
        val sw = File(dir, "sw.nxv"); f.copyTo(sw, true)
        RandomAccessFile(sw, "rw").use { r ->
            val a = ByteArray(full); val b = ByteArray(full)
            r.seek(VaultCodec.DATA_OFF.toLong()); r.readFully(a); r.readFully(b)
            r.seek(VaultCodec.DATA_OFF.toLong()); r.write(b); r.write(a)
        }
        assertTrue(detects(sw))
    }

    @Test fun noncesAndKeysAreNeverReused() {
        val d = ByteArray(1000)
        assertFalse(enc(d, "u1").readBytes().contentEquals(enc(d, "u2").readBytes()))
        val set = HashSet<String>()
        for (i in 0L until 5000) set.add(VaultCodec.nonce(0, i).joinToString(","))
        assertEquals(5000, set.size)
        assertFalse(VaultCodec.nonce(0, 1).contentEquals(VaultCodec.nonce(1, 1)))
        assertEquals(12, VaultCodec.nonce(0, 5).size)
    }

    @Test fun largeFileStreamsWithoutLoadingIntoMemory() {
        val total = 64L * 1024 * 1024
        val src = object : InputStream() {
            var pos = 0L
            override fun read(): Int = if (pos >= total) -1 else ((pos++ * 31).toInt() and 255)
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= total) return -1
                val n = minOf(len.toLong(), total - pos).toInt()
                for (i in 0 until n) b[off + i] = ((pos + i) * 31).toByte()
                pos += n; return n
            }
        }
        val f = File(dir, "big.nxv")
        val res = VaultCodec.encrypt(master, src, meta(), f, rng)
        assertEquals(total, res.plainSize)
        VaultCodec.Reader.open(f, master).use { assertArrayEquals(res.sha256, it.verify()) }
    }
}
