package com.bollshii.droidagent.agent

import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs shell commands as the app user (sh) or as root (su). */
object Shell {
    data class Result(val exitCode: Int, val stdout: String, val stderr: String, val timedOut: Boolean)

    private const val MAX_CAPTURE = 400_000

    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun run(
        command: String,
        asRoot: Boolean = false,
        timeoutSec: Long = 60,
        cwd: File? = null,
        stdin: ByteArray? = null,
    ): Result {
        val pb = if (asRoot) ProcessBuilder("su", "-c", command) else ProcessBuilder("sh", "-c", command)
        if (cwd != null && cwd.isDirectory) pb.directory(cwd)
        val process = pb.start()
        val out = StringBuilder()
        val err = StringBuilder()
        val t1 = thread(isDaemon = true) { capture(process.inputStream, out) }
        val t2 = thread(isDaemon = true) { capture(process.errorStream, err) }
        try {
            process.outputStream.use { os -> if (stdin != null) os.write(stdin) }
        } catch (_: Exception) {
        }
        val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        t1.join(2000)
        t2.join(2000)
        return Result(
            exitCode = if (finished) process.exitValue() else -1,
            stdout = synchronized(out) { out.toString() },
            stderr = synchronized(err) { err.toString() },
            timedOut = !finished,
        )
    }

    /** Opens a stream of a file's bytes through `su -c cat`. */
    fun rootCatStream(path: String): InputStream =
        ProcessBuilder("su", "-c", "cat " + quote(path)).start().inputStream

    fun isRootAvailable(): Boolean = try {
        run("id", asRoot = true, timeoutSec = 10).stdout.contains("uid=0")
    } catch (_: Exception) {
        false
    }

    private fun capture(stream: InputStream, sb: StringBuilder) {
        try {
            stream.bufferedReader().use { r ->
                val buf = CharArray(8192)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    synchronized(sb) {
                        if (sb.length < MAX_CAPTURE) sb.append(buf, 0, minOf(n, MAX_CAPTURE - sb.length))
                    }
                }
            }
        } catch (_: Exception) {
        }
    }
}
