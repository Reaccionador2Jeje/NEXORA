package dev.atdev.nexora

import android.content.Context
import android.os.Build
import java.io.File

/**
 * Contract for the independent NEXORA Linux userspace.
 */
interface LinuxRuntimeEngine {
    fun isInstalled(): Boolean
    fun install(user: String, hostname: String, progress: (String) -> Unit, done: (Boolean, String, Int) -> Unit)
    fun execute(
        command: String,
        user: String,
        uid: Int,
        androidShared: File? = null,
        line: (String) -> Unit,
        done: (Int) -> Unit
    )
}

/**
 * NEXORA's Android ELF launcher.
 *
 * Android blocks direct execve() of app-writable files for modern target SDKs.
 * This backend asks Android's own linker to load the NEXORA musl loader, which
 * then loads the selected AArch64 program. This is host-mode execution: without
 * root or a syscall translation layer it is not a chroot and absolute paths
 * still refer to Android's host filesystem.
 */
class NexoraLinuxRuntime(context: Context) : LinuxRuntimeEngine {
    private val appContext = context.applicationContext
    private val runtimeDirectory = File(appContext.filesDir, "nexora-runtime")
    private val archive = File(runtimeDirectory, "rootfs.tar")
    private val rootfs = File(runtimeDirectory, "rootfs")
    private val readyMarker = File(runtimeDirectory, "rootfs.ready")
    private val androidLinker = File("/system/bin/linker64")

    override fun isInstalled(): Boolean {
        if (!archive.isFile || archive.length() <= 0L || !rootfs.isDirectory || !readyMarker.isFile) return false
        val expected = "${archive.length()}:${archive.lastModified()}"
        return runCatching { readyMarker.readText().trim() == expected }.getOrDefault(false) &&
            (File(rootfs, "bin/busybox").exists() || File(rootfs, "usr/bin/busybox").exists()) &&
            loaderFile().isFile
    }

    override fun install(
        user: String,
        hostname: String,
        progress: (String) -> Unit,
        done: (Boolean, String, Int) -> Unit
    ) {
        done(false, "Select the NEXORA rootfs.tar with rootfs-import first.", 1)
    }

    override fun execute(
        command: String,
        user: String,
        uid: Int,
        androidShared: File?,
        line: (String) -> Unit,
        done: (Int) -> Unit
    ) {
        if (!isInstalled()) {
            line("NEXORA rootfs is not installed. Run rootfs-import first.")
            done(126)
            return
        }
        if (!Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }) {
            line("This NEXORA userspace requires an Android arm64-v8a device.")
            done(126)
            return
        }
        if (!androidLinker.isFile) {
            line("Android system linker /system/bin/linker64 is unavailable.")
            done(126)
            return
        }

        val words = runCatching { splitArguments(command) }.getOrElse {
            line("Command parse error: ${it.message}")
            done(2)
            return
        }
        if (words.isEmpty()) {
            done(0)
            return
        }

        val executable = resolveExecutable(words.first())
        if (executable == null || !executable.isFile) {
            line("NEXORA executable not found inside rootfs: ${words.first()}")
            done(127)
            return
        }
        val loader = loaderFile().takeIf { it.isFile }
        if (loader == null) {
            line("NEXORA musl loader is missing.")
            done(126)
            return
        }

        val temporaryDirectory = File(rootfs, "tmp")
        if (!temporaryDirectory.exists()) temporaryDirectory.mkdirs()
        val home = File(rootfs, "root")
        if (!home.exists()) home.mkdirs()

        Thread {
            var exitCode = 126
            try {
                val processCommand = mutableListOf(
                    androidLinker.absolutePath,
                    loader.canonicalPath,
                    executable.canonicalPath
                )
                processCommand.addAll(words.drop(1))
                val process = ProcessBuilder(processCommand)
                    .directory(temporaryDirectory)
                    .redirectErrorStream(true)
                val environment = process.environment()
                environment["PATH"] = listOf(
                    File(rootfs, "usr/local/bin"),
                    File(rootfs, "usr/bin"),
                    File(rootfs, "bin"),
                    File(rootfs, "usr/sbin"),
                    File(rootfs, "sbin")
                ).joinToString(":") { it.absolutePath }
                environment["HOME"] = home.absolutePath
                environment["TMPDIR"] = temporaryDirectory.absolutePath
                environment["NEXORA_ROOT"] = rootfs.absolutePath
                environment["NEXORA_EXECUTION_MODE"] = "android-linker-host"
                environment["LD_LIBRARY_PATH"] = listOf(
                    File(rootfs, "lib"),
                    File(rootfs, "usr/lib"),
                    File(rootfs, "lib64")
                ).joinToString(":")
                environment["LANG"] = "C.UTF-8"

                val child = process.start()
                child.inputStream.bufferedReader().useLines { output ->
                    output.forEach { line(it) }
                }
                exitCode = child.waitFor()
            } catch (error: Exception) {
                line("NEXORA ELF launch failed: ${error.message ?: error.javaClass.simpleName}")
            }
            done(exitCode)
        }.start()
    }

    private fun loaderFile(): File = sequenceOf(
        File(rootfs, "lib/ld-musl-aarch64.so.1"),
        File(rootfs, "lib64/ld-musl-aarch64.so.1"),
        File(rootfs, "usr/lib/ld-musl-aarch64.so.1")
    ).firstOrNull { it.isFile } ?: File(rootfs, "lib/ld-musl-aarch64.so.1")

    private fun resolveExecutable(requested: String): File? {
        val candidate = if (requested.startsWith("/")) {
            File(rootfs, requested.removePrefix("/"))
        } else if (requested.contains('/')) {
            File(rootfs, requested)
        } else {
            val searchPath = listOf("usr/local/bin", "usr/bin", "bin", "usr/sbin", "sbin")
            searchPath.asSequence()
                .map { File(rootfs, "$it/$requested") }
                .firstOrNull { it.isFile }
                ?: return null
        }
        val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        val root = rootfs.canonicalFile
        return canonical.takeIf { it.toPath().startsWith(root.toPath()) }
    }

    private fun splitArguments(command: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaping = false
        for (character in command) {
            when {
                escaping -> {
                    current.append(character)
                    escaping = false
                }
                character == '\\' && quote != '\'' -> escaping = true
                quote != null && character == quote -> quote = null
                quote == null && (character == '\'' || character == '"') -> quote = character
                quote == null && character.isWhitespace() -> {
                    if (current.isNotEmpty()) {
                        result += current.toString()
                        current.setLength(0)
                    }
                }
                else -> current.append(character)
            }
        }
        require(!escaping) { "unfinished escape" }
        require(quote == null) { "unclosed quote" }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }
}

object LinuxRuntimeFactory {
    fun create(context: Context): LinuxRuntimeEngine =
        NexoraLinuxRuntime(context.applicationContext)
}
