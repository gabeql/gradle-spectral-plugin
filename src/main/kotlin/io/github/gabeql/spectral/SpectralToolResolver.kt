package io.github.gabeql.spectral

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Installs and caches the pinned Spectral CLI described by a [SpectralToolSpec].
 *
 * Design notes:
 *  - The cache lives under the Gradle user home, so the CLI is installed once per machine and shared
 *    by every project and every build, rather than once per project `build/` directory.
 *  - Resolution is guarded by an in-process lock plus an inter-process file lock. Parallel Gradle
 *    workers in one daemon, and concurrent builds in separate processes, can all resolve the same
 *    tool without racing on the same directory.
 *  - Installation is atomic: work happens in a temporary sibling directory that is moved into place
 *    only on success, so an interrupted build can never leave a half-installed prefix that later
 *    looks like a valid cache hit.
 *  - There is **no** fallback to a system-installed `spectral`. If acquisition fails the build fails
 *    with an actionable message, because silently linting with an unpinned local CLI is exactly the
 *    class of drift this plugin exists to remove.
 */
internal class SpectralToolResolver(private val cacheRoot: File) {

    /**
     * Returns the executable for [spec], installing it on first use.
     *
     * @param offline when true, only a pre-populated cache entry is acceptable.
     */
    fun resolve(spec: SpectralToolSpec, offline: Boolean = false): File {
        val installDir = File(cacheRoot, spec.cacheKey)
        val marker = File(installDir, INSTALL_MARKER)

        // Fast path: a completed install needs no lock at all.
        existingExecutable(spec, installDir, marker)?.let { return it }

        if (offline) {
            throw SpectralToolException(
                "Gradle is running in --offline mode but Spectral ${spec.version} is not in the " +
                    "local tool cache ($installDir). Run once with network access to populate it.",
            )
        }

        return withLock(installDir) {
            // Re-check under the lock: another process may have installed while we waited.
            existingExecutable(spec, installDir, marker) ?: install(spec, installDir, marker)
        }
    }

    private fun existingExecutable(spec: SpectralToolSpec, installDir: File, marker: File): File? {
        if (!marker.isFile) return null
        return executableIn(spec, installDir).takeIf { it.isFile }
    }

    /** The location the executable occupies once [spec] is installed into [installDir]. */
    private fun executableIn(spec: SpectralToolSpec, installDir: File): File {
        val binDir = File(installDir, "node_modules/.bin")
        // npm writes three shims on every platform: an extensionless Bourne script, a `.cmd` and a
        // `.ps1`. On Windows the Bourne script exists but is not executable by CreateProcess, so the
        // `.cmd` must take precedence rather than act as a fallback.
        if (HostOs.current() == HostOs.WINDOWS) {
            val cmd = File(binDir, "${spec.binName}.cmd")
            if (cmd.isFile) return cmd
        }
        return File(binDir, spec.binName)
    }

    private fun install(spec: SpectralToolSpec, installDir: File, marker: File): File {
        // Unique per process *and* per thread: the in-process lock serialises same-tool installs, but
        // unrelated versions install concurrently and must never share a staging path.
        val staging = File(
            installDir.parentFile,
            "${installDir.name}.tmp-${ProcessHandle.current().pid()}-${Thread.currentThread().id}",
        )
        staging.deleteRecursively()
        staging.mkdirs()

        try {
            installNpmPackage(spec, staging)

            val executable = executableIn(spec, staging)
            if (!executable.isFile) {
                throw SpectralToolException(
                    "Installed ${spec.coordinate} but no executable appeared at " +
                        "${executable.relativeToOrSelf(staging)}.",
                )
            }
            executable.setExecutable(true, false)
            // The marker is written last, so a directory only ever looks complete once it is.
            File(staging, INSTALL_MARKER).writeText("${spec.toolName} ${spec.version}\n")

            publish(staging, installDir)
        } catch (t: Throwable) {
            staging.deleteRecursively()
            throw t
        }

        val executable = executableIn(spec, installDir)
        executable.setExecutable(true, false)
        check(marker.isFile) { "Install marker missing after installing ${spec.coordinate}." }
        return executable
    }

    /**
     * Moves a completed staging directory into its final location.
     *
     * The existing entry is only removed once the replacement is ready to take its place, and any
     * failure clears the destination entirely. A half-copied directory must never survive, because
     * [existingExecutable] would then treat it as a valid cache hit forever.
     */
    private fun publish(staging: File, installDir: File) {
        installDir.parentFile?.mkdirs()

        try {
            Files.move(
                staging.toPath(),
                installDir.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            return
        } catch (_: IOException) {
            // Atomic move is unavailable across filesystems; fall through to the copy path.
        } catch (_: UnsupportedOperationException) {
            // Likewise on filesystems that cannot honour ATOMIC_MOVE.
        }

        try {
            installDir.deleteRecursively()
            staging.copyRecursively(installDir, overwrite = true)
            staging.deleteRecursively()
        } catch (t: Throwable) {
            // A partial copy is worse than no copy: it would look complete to later builds.
            installDir.deleteRecursively()
            throw t
        }
    }

    private fun installNpmPackage(spec: SpectralToolSpec, staging: File) {
        val npm = findNpm()
            ?: throw SpectralToolException(
                "Could not find an 'npm' executable on PATH, which is required to install " +
                    "${spec.coordinate}. Install Node.js (which bundles npm), or set the " +
                    "SPECTRAL_NPM environment variable to an npm executable.",
            )

        // A local prefix keeps the install completely private to this cache entry; the globally
        // installed CLI (if any) is never consulted.
        val command = mutableListOf(
            npm.absolutePath,
            "install",
            spec.coordinate,
            "--prefix", staging.absolutePath,
            "--no-save",
            "--no-audit",
            "--no-fund",
            "--no-package-lock",
            "--loglevel", "error",
        )
        spec.registryUrl?.let { command += listOf("--registry", it) }

        // npm resolves `bin` links relative to the prefix only when a package.json exists there.
        File(staging, "package.json").writeText(
            """{"name":"spectral-tool-cache","version":"0.0.0","private":true}""" + "\n",
        )

        // Output goes to a file rather than a pipe. Reading a pipe inline would block until npm
        // closes stdout, which only happens when it exits, so `waitFor(timeout)` could never fire and
        // a stalled npm would hang the build forever while holding the install lock.
        val logFile = File(staging, "npm-install.log")
        val process = ProcessBuilder(command)
            .directory(staging)
            .redirectErrorStream(true)
            .redirectOutput(logFile)
            .start()
        // Nothing is ever written to npm's stdin; closing it prevents a prompt from blocking forever.
        process.outputStream.close()

        val finished = process.waitFor(NPM_TIMEOUT_MINUTES, TimeUnit.MINUTES)
        if (!finished) {
            process.destroyForcibly()
            throw SpectralToolException(
                "Timed out after $NPM_TIMEOUT_MINUTES minutes installing ${spec.coordinate}.",
            )
        }

        val output = logFile.takeIf { it.isFile }?.readText().orEmpty()
        if (process.exitValue() != 0) {
            throw SpectralToolException(
                "npm failed to install ${spec.coordinate} (exit ${process.exitValue()}).\n" +
                    output.trim().ifEmpty { "<no output>" },
            )
        }
        logFile.delete()
    }

    private fun findNpm(): File? {
        System.getenv("SPECTRAL_NPM")?.let { override ->
            val file = File(override)
            if (file.isFile) return file
        }

        val names = if (HostOs.current() == HostOs.WINDOWS) {
            listOf("npm.cmd", "npm.exe", "npm")
        } else {
            listOf("npm")
        }
        val pathEntries = System.getenv("PATH")?.split(File.pathSeparator).orEmpty()
        for (entry in pathEntries) {
            if (entry.isBlank()) continue
            for (name in names) {
                val candidate = File(entry, name)
                if (candidate.isFile && candidate.canExecute()) return candidate
            }
        }
        return null
    }

    /**
     * Serialises acquisition of one cache entry, both within this JVM and across processes.
     *
     * Two layers are needed. A [java.nio.channels.FileLock] is owned by the *JVM*, not the thread, so
     * a second thread in the same Gradle daemon asking for a lock the daemon already holds gets an
     * [java.nio.channels.OverlappingFileLockException] rather than blocking. The in-process lock
     * keyed on the cache entry absorbs that case; the file lock then handles genuinely separate
     * processes.
     */
    private fun <T> withLock(installDir: File, action: () -> T): T {
        val inProcessLock = IN_PROCESS_LOCKS.computeIfAbsent(installDir.absolutePath) { ReentrantLock() }
        inProcessLock.withLock {
            val lockFile = File(installDir.parentFile, "${installDir.name}.lock")
            lockFile.parentFile?.mkdirs()
            RandomAccessFile(lockFile, "rw").use { raf ->
                raf.channel.use { channel: FileChannel ->
                    val lock = channel.lock()
                    try {
                        return action()
                    } finally {
                        lock.release()
                    }
                }
            }
        }
    }

    companion object {
        private const val INSTALL_MARKER = ".install-complete"
        private const val NPM_TIMEOUT_MINUTES = 10L

        /**
         * Per-cache-entry locks, shared by every resolver in this JVM.
         *
         * Bounded by the number of distinct pinned versions a build uses, so it does not grow without
         * limit.
         */
        private val IN_PROCESS_LOCKS = ConcurrentHashMap<String, ReentrantLock>()

        /** Directory under the Gradle user home that holds every cached CLI. */
        const val CACHE_DIR_NAME: String = "spectral-cli"
    }
}

/** Raised when the pinned Spectral CLI cannot be acquired. Never recovered from by using `PATH`. */
class SpectralToolException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
