package dev.atdev.nexora

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Imports the NEXORA-produced rootfs archive without extracting or executing it.
 * The archive is accepted only when it contains the expected AArch64/musl
 * userspace markers and the NEXORA issue file.
 */
object NexoraRootfsArchive {
    private const val MAX_ARCHIVE_BYTES = 2L * 1024L * 1024L * 1024L
    private const val MAX_EXPANDED_BYTES = 4L * 1024L * 1024L * 1024L
    private const val MAX_ENTRIES = 200_000

    fun install(source: InputStream, runtimeDirectory: File) {
        require(runtimeDirectory.exists() || runtimeDirectory.mkdirs()) {
            "could not create NEXORA runtime directory"
        }
        val temporary = File(runtimeDirectory, "rootfs.tar.importing")
        val destination = File(runtimeDirectory, "rootfs.tar")
        val marker = File(runtimeDirectory, "rootfs.ready")
        try {
            var copied = 0L
            source.use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        require(copied <= MAX_ARCHIVE_BYTES) {
                            "rootfs archive exceeds the 2 GiB import limit"
                        }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            require(copied > 1024L) { "selected file is too small to be a rootfs archive" }
            validate(temporary)

            try {
                Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            marker.writeText("${destination.length()}:${destination.lastModified()}", Charsets.UTF_8)
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    fun validate(archive: File) {
        require(archive.isFile && archive.length() > 0L) { "rootfs archive is missing or empty" }
        var entries = 0
        var expandedBytes = 0L
        var hasBusybox = false
        var hasMuslLoader = false
        var issue = ByteArray(0)

        TarArchiveInputStream(BufferedInputStream(archive.inputStream())).use { tar ->
            while (true) {
                val entry = tar.nextTarEntry ?: break
                entries += 1
                require(entries <= MAX_ENTRIES) { "rootfs contains too many archive entries" }
                val normalized = normalizeEntry(entry.name)
                if (entry.size > 0L) {
                    expandedBytes += entry.size
                    require(expandedBytes <= MAX_EXPANDED_BYTES) {
                        "rootfs expanded size exceeds the 4 GiB validation limit"
                    }
                }
                if (normalized == "bin/busybox") hasBusybox = true
                if (normalized == "lib/ld-musl-aarch64.so.1" ||
                    normalized == "lib64/ld-musl-aarch64.so.1"
                ) hasMuslLoader = true
                if (normalized == "etc/issue") {
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(1024)
                    while (true) {
                        val count = tar.read(buffer)
                        if (count < 0) break
                        if (output.size() + count > 4096) {
                            output.write(buffer, 0, 4096 - output.size())
                            break
                        }
                        output.write(buffer, 0, count)
                    }
                    issue = output.toByteArray()
                }
            }
        }

        require(hasBusybox) { "not a NEXORA rootfs: bin/busybox is missing" }
        require(hasMuslLoader) { "not an AArch64/musl rootfs: musl dynamic loader is missing" }
        require(issue.toString(Charsets.UTF_8).contains("NEXORA", ignoreCase = true)) {
            "rootfs identity check failed: /etc/issue does not identify NEXORA"
        }
    }

    private fun normalizeEntry(rawName: String): String {
        var name = rawName.replace('\\\\', '/')
        while (name.startsWith("./")) name = name.removePrefix("./")
        require(!name.startsWith("/")) { "rootfs contains an absolute archive path" }
        val segments = name.split('/')
        require(segments.none { it == ".." }) { "rootfs contains a parent-directory path" }
        return segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
    }
}
