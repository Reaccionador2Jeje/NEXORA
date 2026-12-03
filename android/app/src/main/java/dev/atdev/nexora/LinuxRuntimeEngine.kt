package dev.atdev.nexora

import android.content.Context
import java.io.File

/**
 * Contract for the independent NEXORA Linux userspace.
 * No guest distribution, emulator, QEMU, or imported distribution rootfs.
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
 * Honest bootstrap boundary: a built rootfs is not treated as executable until
 * the Android ELF execution backend has passed device-level tests.
 */
class NexoraLinuxRuntime(context: Context) : LinuxRuntimeEngine {
    private val runtimeDirectory = File(context.filesDir, "nexora-runtime")
    private val rootfs = File(runtimeDirectory, "rootfs.tar")
    private val readyMarker = File(runtimeDirectory, "rootfs.ready")

    override fun isInstalled(): Boolean = rootfs.isFile && rootfs.length() > 0L &&
        readyMarker.isFile && readyMarker.readText().trim() == "${rootfs.length()}:${rootfs.lastModified()}"

    override fun install(
        user: String,
        hostname: String,
        progress: (String) -> Unit,
        done: (Boolean, String, Int) -> Unit
    ) {
        progress("NEXORA Runtime: checking the native AArch64 userspace.")
        done(false, "The NEXORA Linux userspace artifact is not installed yet.", 1)
    }

    override fun execute(
        command: String,
        user: String,
        uid: Int,
        androidShared: File?,
        line: (String) -> Unit,
        done: (Int) -> Unit
    ) {
        line("NEXORA Linux ELF execution backend is not active; refusing to simulate Linux command output.")
        done(126)
    }
}

object LinuxRuntimeFactory {
    fun create(context: Context): LinuxRuntimeEngine =
        NexoraLinuxRuntime(context.applicationContext)
}
