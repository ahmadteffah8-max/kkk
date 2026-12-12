package com.nexa.files

import com.nexa.files.archive.ArchFormat
import com.nexa.files.archive.ArchiveException
import com.nexa.files.archive.ArchiveManager
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveManagerTest {
    private lateinit var dir: File
    @Before fun setUp() { dir = java.nio.file.Files.createTempDirectory("nxa").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun src(): File {
        val s = File(dir, "src"); File(s, "sub").mkdirs()
        File(s, "a.txt").writeText("hello A")
        File(s, "sub/b.txt").writeText("hello B")
        File(s, "empty").mkdirs()
        return s
    }
    private val never = { false }
    private fun extract(a: File, sel: Set<String>? = null, pw: CharArray? = null): File {
        val out = File(dir, "out_" + System.nanoTime())
        ArchiveManager.extract(a, out, sel, pw, { _, _ -> }, never)
        return out
    }

    @Test fun formatDetection() {
        assertEquals(ArchFormat.ZIP, ArchiveManager.format("A.ZIP")); assertEquals(ArchFormat.RAR, ArchiveManager.format("x.rar"))
        assertEquals(ArchFormat.SEVENZ, ArchiveManager.format("x.7z")); assertEquals(ArchFormat.TAR_GZ, ArchiveManager.format("x.tar.gz"))
        assertEquals(ArchFormat.TAR, ArchiveManager.format("x.tar")); assertEquals(ArchFormat.GZ, ArchiveManager.format("x.gz"))
    }

    @Test fun zipCreateListExtractAndPartial() {
        val z = File(dir, "t.zip")
        ArchiveManager.createZip(listOf(src()), z, null, { _, _ -> }, never)
        val names = ArchiveManager.list(z).map { it.path }
        assertTrue(names.any { it.endsWith("a.txt") }); assertTrue(names.any { it.endsWith("sub/b.txt") })
        val all = extract(z)
        assertEquals("hello B", File(all, "src/sub/b.txt").readText())
        assertTrue(File(all, "src/empty").isDirectory)
        val one = extract(z, setOf("src/a.txt"))
        assertTrue(File(one, "src/a.txt").exists()); assertFalse(File(one, "src/sub/b.txt").exists())
    }

    @Test fun zipAes256Password() {
        val z = File(dir, "p.zip")
        ArchiveManager.createZip(listOf(File(src(), "a.txt")), z, "s3cret!".toCharArray(), { _, _ -> }, never)
        assertTrue(ArchiveManager.needsPassword(z))
        try { ArchiveManager.list(z, null); fail() } catch (e: ArchiveException) { assertEquals(ArchiveException.Kind.PASSWORD_REQUIRED, e.kind) }
        try { extract(z, null, "wrong".toCharArray()); fail() } catch (e: ArchiveException) { assertEquals(ArchiveException.Kind.WRONG_PASSWORD, e.kind) }
        assertEquals("hello A", File(extract(z, null, "s3cret!".toCharArray()), "a.txt").readText())
    }

    @Test fun sevenZip() {
        val f = File(dir, "t.7z")
        SevenZOutputFile(f).use { o ->
            val e = o.createArchiveEntry(File(src(), "a.txt"), "a.txt"); o.putArchiveEntry(e); o.write(File(src(), "a.txt").readBytes()); o.closeArchiveEntry()
        }
        assertEquals("hello A", File(extract(f), "a.txt").readText())
    }

    @Test fun tarGzAndGz() {
        val t = File(dir, "t.tar.gz")
        TarArchiveOutputStream(GzipCompressorOutputStream(FileOutputStream(t))).use { o ->
            val data = "hello T".toByteArray()
            val e = TarArchiveEntry("d/t.txt"); e.size = data.size.toLong(); o.putArchiveEntry(e); o.write(data); o.closeArchiveEntry()
        }
        assertEquals("hello T", File(extract(t), "d/t.txt").readText())
        val g = File(dir, "note.txt.gz")
        GzipCompressorOutputStream(FileOutputStream(g)).use { it.write("gz!".toByteArray()) }
        assertEquals("gz!", File(extract(g), "note.txt").readText())
    }

    @Test fun zipSlipIsBlocked() {
        val z = File(dir, "evil.zip")
        ZipOutputStream(FileOutputStream(z)).use { o -> o.putNextEntry(ZipEntry("../evil.txt")); o.write("x".toByteArray()); o.closeEntry() }
        try { extract(z); fail("path traversal not blocked") } catch (e: ArchiveException) { assertEquals(ArchiveException.Kind.UNSAFE, e.kind) }
        assertFalse(File(dir, "evil.txt").exists())
    }

    @Test fun corruptArchiveDoesNotCrash() {
        val z = File(dir, "bad.zip"); z.writeBytes(ByteArray(500) { it.toByte() })
        try { ArchiveManager.list(z); fail() } catch (e: ArchiveException) { assertNotNull(e.kind) }
        val r = File(dir, "bad.rar"); r.writeBytes(ByteArray(500) { it.toByte() })
        try { ArchiveManager.list(r); fail() } catch (e: ArchiveException) { assertNotNull(e.kind) }
        val s = File(dir, "bad.7z"); s.writeBytes(ByteArray(500) { it.toByte() })
        try { ArchiveManager.list(s); fail() } catch (e: ArchiveException) { assertNotNull(e.kind) }
    }
}
