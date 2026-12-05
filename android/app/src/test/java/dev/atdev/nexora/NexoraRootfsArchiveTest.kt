package dev.atdev.nexora

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class NexoraRootfsArchiveTest {
    @Test
    fun acceptsNexoraAarch64MuslRootfsAndWritesReadyMarker() {
        val directory = java.nio.file.Files.createTempDirectory("nexora-rootfs-test").toFile()
        try {
            NexoraRootfsArchive.install(ByteArrayInputStream(validRootfs()), directory)
            assertTrue(File(directory, "rootfs.tar").isFile)
            assertTrue(File(directory, "rootfs/bin/busybox").isFile)
            assertTrue(File(directory, "rootfs/lib/ld-musl-aarch64.so.1").isFile)
            assertTrue(File(directory, "rootfs/etc/issue").readText().contains("NEXORA"))
            assertTrue(File(directory, "rootfs.ready").readText().startsWith(File(directory, "rootfs.tar").length().toString()))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsArchiveWithParentTraversal() {
        val directory = java.nio.file.Files.createTempDirectory("nexora-rootfs-invalid").toFile()
        try {
            val archive = File(directory, "unsafe.tar")
            archive.writeBytes(validRootfs(includeTraversal = true))
            try {
                NexoraRootfsArchive.validate(archive)
                fail("unsafe archive path should be rejected")
            } catch (_: IllegalArgumentException) {
                // Expected: archive paths must remain inside the rootfs namespace.
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun validRootfs(includeTraversal: Boolean = false): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(bytes).use { tar ->
            add(tar, "./bin/busybox", "busybox")
            add(tar, "./lib/ld-musl-aarch64.so.1", "musl-loader")
            add(tar, "./etc/issue", "NEXORA Runtime\\n")
            if (includeTraversal) add(tar, "../outside", "nope")
        }
        return bytes.toByteArray()
    }

    private fun add(tar: TarArchiveOutputStream, name: String, value: String) {
        val data = value.toByteArray(Charsets.UTF_8)
        val entry = TarArchiveEntry(name).apply {
            size = data.size.toLong()
            mode = if (name.contains("busybox") || name.contains("ld-musl")) 0b111101101 else 0b110100100
        }
        tar.putArchiveEntry(entry)
        tar.write(data)
        tar.closeArchiveEntry()
    }
}
