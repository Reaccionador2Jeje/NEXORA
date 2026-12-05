package dev.atdev.nexora

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Imports and extracts a NEXORA-produced rootfs.
 *
 * The archive is validated before it replaces the active runtime. Links are
 * deferred until regular files have been extracted so an archive cannot use a
 * symlink entry to redirect later writes outside the staging directory.
 */
object NexoraRootfsArchive {
    private const val MAX_ARCHIVE_BYTES = 2L * 1024L * 1024L * 1024L
    private const val MAX_EXPANDED_BYTES = 4L * 1024L * 1024L * 1024L
    private const val MAX_ENTRIES = 200_000

    fun install(source: InputStream, runtimeDirectory: File) {
        require(runtimeDirectory.exists() || runtimeDirectory.mkdirs()) {
            "could not create NEXORA runtime directory"
        }
        val temporaryArchive = File(runtimeDirectory, "rootfs.tar.importing")
        val archive = File(runtimeDirectory, "rootfs.tar")
        val staging = File(runtimeDirectory, "rootfs.new")
        val active = File(runtimeDirectory, "rootfs")
        val previous = File(runtimeDirectory, "rootfs.previous")
        val marker = File(runtimeDirectory, "rootfs.ready")

        try {
            var copied = 0L
            source.use { input ->
                FileOutputStream(temporaryArchive).use { output ->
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
            validate(temporaryArchive)

            staging.deleteRecursively()
            extract(temporaryArchive, staging)
            require(File(staging, "bin/busybox").exists() || File(staging, "usr/bin/busybox").exists()) {
                "extracted rootfs is missing BusyBox"
            }

            previous.deleteRecursively()
            if (active.exists()) {
                require(active.renameTo(previous)) { "could not move the previous NEXORA rootfs aside" }
            }
            try {
                require(staging.renameTo(active)) { "could not activate the extracted NEXORA rootfs" }
                Files.move(
                    temporaryArchive.toPath(),
                    archive.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (error: Exception) {
                active.deleteRecursively()
                if (previous.exists()) previous.renameTo(active)
                throw error
            }
            previous.deleteRecursively()
            marker.writeText("${archive.length()}:${archive.lastModified()}", Charsets.UTF_8)
        } catch (error: Exception) {
            temporaryArchive.delete()
            staging.deleteRecursively()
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
                if (normalized == "bin/busybox" || normalized == "usr/bin/busybox") hasBusybox = true
                if (normalized == "lib/ld-musl-aarch64.so.1" ||
                    normalized == "lib64/ld-musl-aarch64.so.1" ||
                    normalized == "usr/lib/ld-musl-aarch64.so.1"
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

    private fun extract(archive: File, destination: File) {
        require(destination.mkdirs()) { "could not create rootfs staging directory" }
        val root = destination.canonicalFile.toPath()
        val deferredLinks = mutableListOf<org.apache.commons.compress.archivers.tar.TarArchiveEntry>()
        var entries = 0
        var expandedBytes = 0L

        TarArchiveInputStream(BufferedInputStream(archive.inputStream())).use { tar ->
            while (true) {
                val entry = tar.nextTarEntry ?: break
                entries += 1
                require(entries <= MAX_ENTRIES) { "rootfs contains too many archive entries" }
                val relative = normalizeEntry(entry.name)
                if (relative.isEmpty()) continue
                if (entry.size > 0L) {
                    expandedBytes += entry.size
                    require(expandedBytes <= MAX_EXPANDED_BYTES) {
                        "rootfs expanded size exceeds the 4 GiB extraction limit"
                    }
                }
                val target = root.resolve(relative).normalize()
                require(target.startsWith(root)) { "rootfs entry escapes its staging directory" }

                when {
                    entry.isSymbolicLink || entry.isLink -> deferredLinks += entry
                    entry.isDirectory -> {
                        ensureSafeParent(root, target)
                        Files.createDirectories(target)
                        applyMode(target.toFile(), entry.mode, directory = true)
                    }
                    entry.isFile -> {
                        ensureSafeParent(root, target)
                        require(!Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                            "duplicate rootfs file path: $relative"
                        }
                        Files.createDirectories(target.parent)
                        Files.newOutputStream(target).use { output -> tar.copyTo(output) }
                        applyMode(target.toFile(), entry.mode, directory = false)
                    }
                    else -> {
                        // Device nodes, sockets and FIFOs are intentionally not created in an app sandbox.
                        val skipBuffer = ByteArray(8192)
                        while (tar.read(skipBuffer) >= 0) { /* consume unsupported entry */ }
                    }
                }
            }
        }

        deferredLinks.forEach { entry ->
            val relative = normalizeEntry(entry.name)
            val target = root.resolve(relative).normalize()
            require(target.startsWith(root)) { "rootfs link path escapes its staging directory" }
            ensureSafeParent(root, target)
            require(!Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                "duplicate rootfs path: $relative"
            }
            Files.createDirectories(target.parent)

            if (entry.isSymbolicLink) {
                val rawLink = entry.linkName
                val resolved = resolveLinkTarget(root, target.parent, rawLink)
                val linkValue = if (rawLink.startsWith("/")) target.parent.relativize(resolved) else java.nio.file.Paths.get(rawLink)
                Files.createSymbolicLink(target, linkValue)
            } else if (entry.isLink) {
                val linkSource = root.resolve(normalizeEntry(entry.linkName)).normalize()
                require(linkSource.startsWith(root) && Files.isRegularFile(linkSource)) {
                    "invalid rootfs hard-link target: ${entry.linkName}"
                }
                Files.createLink(target, linkSource)
            }
        }
    }

    private fun resolveLinkTarget(root: Path, parent: Path, rawTarget: String): Path {
        val resolved = if (rawTarget.startsWith("/")) {
            root.resolve(rawTarget.removePrefix("/")).normalize()
        } else {
            parent.resolve(rawTarget).normalize()
        }
        require(resolved.startsWith(root)) { "rootfs symlink points outside its filesystem: $rawTarget" }
        return resolved
    }

    private fun ensureSafeParent(root: Path, target: Path) {
        var parent = target.parent ?: root
        while (parent != root && parent.startsWith(root)) {
            if (Files.exists(parent, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                require(!Files.isSymbolicLink(parent)) { "rootfs archive attempts to write through a symlink" }
            }
            parent = parent.parent ?: root
        }
        require(parent == root) { "rootfs path escapes its staging directory" }
    }

    private fun applyMode(file: File, mode: Int, directory: Boolean) {
        file.setReadable(mode and 0b100100100 != 0, false)
        file.setWritable(mode and 0b010010010 != 0, false)
        file.setExecutable(directory || mode and 0b001001001 != 0, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
    }

    private fun normalizeEntry(rawName: String): String {
        var name = rawName.replace('\\', '/')
        while (name.startsWith("./")) name = name.removePrefix("./")
        require(!name.startsWith("/")) { "rootfs contains an absolute archive path" }
        val segments = name.split('/')
        require(segments.none { it == ".." }) { "rootfs contains a parent-directory path" }
        return segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
    }
}
