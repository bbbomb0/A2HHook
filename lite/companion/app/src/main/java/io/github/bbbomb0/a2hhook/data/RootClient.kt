// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

enum class RootAccessStatus {
    GRANTED,
    NOT_AUTHORIZED,
    DENIED,
    UNAVAILABLE,
    MODULE_MISSING,
    DAEMON_UNAVAILABLE,
    TIMEOUT,
    CONFLICT,
    CAPACITY_EXCEEDED,
    UNSUPPORTED,
    COMMAND_FAILED,
}

data class RootCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val status: RootAccessStatus,
)

enum class WatchEndReason {
    CANCELLED,
    STREAM_EOF,
    ROOT_DENIED,
    ROOT_NOT_AUTHORIZED,
    ROOT_UNAVAILABLE,
    MODULE_MISSING,
    DAEMON_UNAVAILABLE,
    ERROR,
}

interface RootCommandExecutor {
    suspend fun status(): RootCommandResult
    suspend fun commit(payloadJson: String): RootCommandResult
    suspend fun setMode(mode: String): RootCommandResult
    suspend fun toggleMode(): RootCommandResult
    suspend fun apply(force: Boolean = false): RootCommandResult
    suspend fun reprobe(): RootCommandResult
    suspend fun rollback(): RootCommandResult
    suspend fun probe(): RootCommandResult
    suspend fun diag(): RootCommandResult
    suspend fun logs(lines: Int = 160): RootCommandResult
    suspend fun probeRoot(): RootCommandResult
    suspend fun watch(
        onConnected: () -> Unit,
        onSnapshot: (StateSnapshot) -> Unit,
    ): WatchEndReason

    /** Gracefully closes the persistent command shell when idle (e.g. on `onStop()`). */
    fun closeCommandShell() {}

    /** Unconditionally terminates the persistent command shell immediately (e.g. on `onCleared()`). */
    fun forceCloseCommandShell() {}
}

internal data class FramedStreamRead(
    val text: String,
    val exitCode: Int?,
    val sentinelFound: Boolean,
)

/**
 * Pure delimited command framing protocol for the persistent interactive root shell.
 *
 * Uses separate stdout and stderr sentinel lines so arbitrary UTF-8 stdout (including JSON with
 * or without trailing newlines) never interleaves with stderr and preserves exact exit codes.
 */
internal object RootShellFramer {
    private const val MAX_STDIN_CHARS = 65_536

    fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"

    /**
     * Wraps [command] (and optional [stdinPayload] via shell-builtin `printf '%s' ... |`)
     * with unique stdout (`<token>:<rc>`) and stderr (`<token>`) end-of-command sentinels.
     */
    fun buildFramedScript(
        command: String,
        stdinPayload: String?,
        token: String,
    ): String {
        val body = if (stdinPayload != null) {
            require(!stdinPayload.contains('\u0000')) { "NUL byte forbidden in stdin payload" }
            require(stdinPayload.length <= MAX_STDIN_CHARS) { "stdin payload exceeds limit" }
            "printf '%s' ${shellQuote(stdinPayload)} | $command"
        } else {
            command
        }
        // Single subshell ensures `exit` inside command or pipeline never terminates our worker shell
        // while preserving exact `$?` (last pipeline stage in POSIX sh / mksh).
        return "( $body ); __a2h_rc=\$?; printf '\\n%s:%d\\n' '$token' \"\$__a2h_rc\"; printf '\\n%s\\n' '$token' >&2\n"
    }

    /**
     * Losslessly reads lines from [reader] until the sentinel line is observed (or EOF).
     * Because the script always prints a synthetic leading `\n` right before `<token>`,
     * collecting lines separated by `\n` reproduces the exact original output (with or without
     * trailing newline), while bounding retained characters to [maxChars] without losing sync.
     */
    fun readUntilSentinel(
        reader: BufferedReader,
        token: String,
        expectExitCode: Boolean,
        maxChars: Int,
    ): FramedStreamRead {
        val sb = StringBuilder(256)
        val prefix = if (expectExitCode) "$token:" else token
        var lineCount = 0
        var truncated = false
        while (true) {
            val line = reader.readLine() ?: return FramedStreamRead(
                text = sb.toString(),
                exitCode = null,
                sentinelFound = false,
            )
            if (expectExitCode) {
                if (line.startsWith(prefix)) {
                    val code = line.substring(prefix.length).trim().toIntOrNull()
                    return FramedStreamRead(
                        text = sb.toString(),
                        exitCode = code,
                        sentinelFound = code != null,
                    )
                }
            } else if (line == prefix) {
                return FramedStreamRead(
                    text = sb.toString(),
                    exitCode = null,
                    sentinelFound = true,
                )
            }

            if (!truncated) {
                if (lineCount > 0) {
                    if (sb.length < maxChars) sb.append('\n') else truncated = true
                }
                if (!truncated && line.isNotEmpty()) {
                    val remaining = maxChars - sb.length
                    if (remaining > 0) {
                        if (line.length <= remaining) {
                            sb.append(line)
                        } else {
                            sb.append(line, 0, remaining)
                            truncated = true
                        }
                    } else {
                        truncated = true
                    }
                }
            }
            lineCount++
        }
    }
}

/**
 * Persistent interactive `su -c sh` command worker shell.
 *
 * Eliminates the ~80–150 ms per-command `su` fork & SELinux domain transition tax by keeping
 * a single non-TTY root `sh` process alive while foregrounded, framing each command with unique
 * stdout/stderr sentinels, auto-respawning transparently on broken pipe, and tearing down cleanly
 * on timeout, coroutine cancellation, or Activity `onStop()`.
 */
internal class PersistentRootShell(
    private val processFactory: () -> Process = { ProcessBuilder("su", "-c", "sh").start() },
) {
    private class ShellSession(
        val process: Process,
        val tag: String,
    ) {
        val stdin: OutputStream = process.outputStream
        val stdoutReader = BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8), 8192)
        val stderrReader = BufferedReader(InputStreamReader(process.errorStream, StandardCharsets.UTF_8), 2048)
        var completedCommands: Int = 0
    }

    private val lock = Any()
    private var activeSession: ShellSession? = null
    private var inFlight: Boolean = false
    private var closeAfterInFlight: Boolean = false
    private val tokenSeq = AtomicLong(0L)
    private val sessionSeq = AtomicInteger(0)

    /**
     * Executes [command] on the pooled root shell. Callers MUST serialize calls externally
     * (e.g. via [Mutex] or a single-threaded executor).
     */
    fun execute(
        command: String,
        stdinPayload: String? = null,
        timeoutMs: Long = 10_000L,
        retryOnStalePipe: Boolean = true,
    ): RootCommandResult {
        if (command.isBlank() || command.length > 32_768 || timeoutMs !in 1..30_000) {
            return RootCommandResult(2, "", "invalid-command-args", RootAccessStatus.COMMAND_FAILED)
        }
        if (stdinPayload != null && stdinPayload.contains('\u0000')) {
            return RootCommandResult(2, "", "invalid-stdin-payload", RootAccessStatus.COMMAND_FAILED)
        }

        synchronized(lock) {
            closeAfterInFlight = false
            inFlight = true
        }
        try {
            var attempt = 0
            while (attempt < 2) {
                attempt++
                val (session, wasReused) = try {
                    acquireSession()
                } catch (e: IOException) {
                    return RootCommandResult(1, "", formatException(e), RootAccessStatus.UNAVAILABLE)
                } catch (e: Exception) {
                    return RootCommandResult(1, "", formatException(e), RootAccessStatus.COMMAND_FAILED)
                }

                val token = "__A2H_EOC_${session.tag}_${tokenSeq.incrementAndGet()}__"
                val framedScript = try {
                    RootShellFramer.buildFramedScript(command, stdinPayload, token)
                } catch (e: IllegalArgumentException) {
                    return RootCommandResult(2, "", e.message ?: "invalid-payload", RootAccessStatus.COMMAND_FAILED)
                }

                // Write framed command to persistent shell stdin
                try {
                    session.stdin.write(framedScript.toByteArray(StandardCharsets.UTF_8))
                    session.stdin.flush()
                } catch (e: IOException) {
                    destroySession(session)
                    if (wasReused && attempt == 1) {
                        // Shell died while idle before accepting this command: respawn once cleanly.
                        continue
                    }
                    return RootCommandResult(1, "", formatException(e), RootAccessStatus.UNAVAILABLE)
                }

                val outFuture: Future<FramedStreamRead> = STDOUT_POOL.submit(Callable {
                    RootShellFramer.readUntilSentinel(
                        reader = session.stdoutReader,
                        token = token,
                        expectExitCode = true,
                        maxChars = MAX_STDOUT_CHARS,
                    )
                })
                val errFuture: Future<FramedStreamRead> = STDERR_POOL.submit(Callable {
                    RootShellFramer.readUntilSentinel(
                        reader = session.stderrReader,
                        token = token,
                        expectExitCode = false,
                        maxChars = MAX_STDERR_CHARS,
                    )
                })

                val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
                val outRead = awaitFuture(outFuture, deadlineNanos)
                val errRead = awaitFuture(errFuture, deadlineNanos)

                if (outRead == null || errRead == null) {
                    // Timeout or interruption: tear down stuck shell to unblock readers immediately.
                    destroySession(session)
                    outFuture.cancel(true)
                    errFuture.cancel(true)
                    if (Thread.currentThread().isInterrupted) {
                        return RootCommandResult(130, "", "cancelled", RootAccessStatus.COMMAND_FAILED)
                    }
                    return RootCommandResult(124, "", "command-timeout", RootAccessStatus.TIMEOUT)
                }

                if (outRead.sentinelFound && errRead.sentinelFound && outRead.exitCode != null) {
                    session.completedCommands++
                    val code = outRead.exitCode
                    val status = RootClient.classifyExitStatus(code, outRead.text, errRead.text, finished = true)
                    return RootCommandResult(code, outRead.text, errRead.text, status)
                }

                // Pipe broke / shell exited before sentinel (e.g., su denied or killed mid-flight).
                val procExit = waitAndDestroySession(session)
                if (wasReused && retryOnStalePipe && attempt == 1 && outRead.text.isEmpty() && errRead.text.isEmpty()) {
                    // Stale idle shell closed before running our command: transparent single respawn.
                    continue
                }
                val effectiveCode = if (procExit != 0) procExit else 1
                val status = RootClient.classifyExitStatus(effectiveCode, outRead.text, errRead.text, finished = true)
                return RootCommandResult(effectiveCode, outRead.text, errRead.text, status)
            }
            return RootCommandResult(1, "", "shell-respawn-exhausted", RootAccessStatus.UNAVAILABLE)
        } finally {
            var sessionToClose: ShellSession? = null
            synchronized(lock) {
                inFlight = false
                if (closeAfterInFlight) {
                    closeAfterInFlight = false
                    sessionToClose = activeSession
                    activeSession = null
                }
            }
            sessionToClose?.let { shutdownGracefully(it) }
        }
    }

    /**
     * Gracefully closes the shell immediately if idle, or immediately after the current command
     * finishes so an in-flight mode switch/commit is never lost on rapid `onStop()`.
     */
    fun closeWhenIdle() {
        val toClose: ShellSession? = synchronized(lock) {
            if (inFlight) {
                closeAfterInFlight = true
                null
            } else {
                val existing = activeSession
                activeSession = null
                existing
            }
        }
        toClose?.let { shutdownGracefully(it) }
    }

    /** Unconditionally terminates any active shell immediately (used on cancellation or shutdown). */
    fun forceClose() {
        val toClose: ShellSession? = synchronized(lock) {
            closeAfterInFlight = false
            val existing = activeSession
            activeSession = null
            existing
        }
        toClose?.let { RootClient.destroyQuietly(it.process) }
    }

    internal fun isSessionAliveForTest(): Boolean = synchronized(lock) {
        activeSession?.process?.isAlive == true
    }

    private fun acquireSession(): Pair<ShellSession, Boolean> {
        synchronized(lock) {
            val existing = activeSession
            if (existing != null && existing.process.isAlive) {
                return existing to true
            }
            activeSession = null
            existing?.let { RootClient.destroyQuietly(it.process) }
        }
        val started = processFactory()
        val tag = "${Integer.toHexString(System.nanoTime().toInt())}_${sessionSeq.incrementAndGet()}"
        val fresh = ShellSession(started, tag)
        synchronized(lock) {
            activeSession = fresh
        }
        return fresh to false
    }

    private fun destroySession(session: ShellSession) {
        synchronized(lock) {
            if (activeSession === session) {
                activeSession = null
            }
        }
        RootClient.destroyQuietly(session.process)
    }

    private fun waitAndDestroySession(session: ShellSession): Int {
        synchronized(lock) {
            if (activeSession === session) {
                activeSession = null
            }
        }
        val proc = session.process
        runCatching { proc.outputStream.close() }
        runCatching { proc.waitFor(400, TimeUnit.MILLISECONDS) }
        val exitCode = runCatching { proc.exitValue() }.getOrDefault(-1)
        RootClient.destroyQuietly(proc)
        return exitCode
    }

    private fun shutdownGracefully(session: ShellSession) {
        val proc = session.process
        if (proc.isAlive) {
            runCatching {
                session.stdin.write("exit\n".toByteArray(StandardCharsets.UTF_8))
                session.stdin.flush()
            }
            runCatching { session.stdin.close() }
            runCatching { proc.waitFor(150, TimeUnit.MILLISECONDS) }
        }
        RootClient.destroyQuietly(proc)
    }

    private fun awaitFuture(future: Future<FramedStreamRead>, deadlineNanos: Long): FramedStreamRead? {
        val remainingNanos = (deadlineNanos - System.nanoTime()).coerceAtLeast(1L)
        return try {
            future.get(remainingNanos, TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: ExecutionException) {
            // Stream closed / IOException while reading
            FramedStreamRead(text = "", exitCode = null, sentinelFound = false)
        }
    }

    private fun formatException(e: Exception): String = buildString {
        append(e.javaClass.simpleName)
        val msg = e.message?.trim()
        if (!msg.isNullOrEmpty()) append(": ").append(msg)
    }

    companion object {
        private const val MAX_STDOUT_CHARS = 512 * 1024
        private const val MAX_STDERR_CHARS = 64 * 1024

        private val STDOUT_POOL = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "a2h-shell-out").apply { isDaemon = true }
        }
        private val STDERR_POOL = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "a2h-shell-err").apply { isDaemon = true }
        }
    }
}

/**
 * Persistent streaming + pooled-shell Root IPC client for `/data/adb/modules/a2h_hook/bin/a2hctl`.
 *
 * Maintains:
 * 1. One lifecycle-bound `a2hctl watch` stream while foregrounded (zero polling!).
 * 2. One Mutex-serialized persistent interactive root worker shell (`su -c sh`) with delimited
 *    framing, eliminating ~80–150 ms per-command `su` fork overhead (sub-15 ms mode/whitelist IPC).
 */
class RootClient internal constructor(
    private val commandShell: PersistentRootShell,
    private val watchProcessFactory: () -> Process = {
        ProcessBuilder("su", "-c", WATCH_COMMAND).start()
    },
) : RootCommandExecutor {
    constructor() : this(PersistentRootShell())

    private val commandMutex = Mutex()

    override suspend fun status(): RootCommandResult =
        runA2hctl("status --json", timeoutMs = 8_000L, idempotent = true)

    override suspend fun commit(payloadJson: String): RootCommandResult =
        runA2hctl("commit --stdin", stdinPayload = payloadJson, timeoutMs = 10_000L, idempotent = false)

    override suspend fun setMode(mode: String): RootCommandResult {
        val safeMode = when (mode) {
            A2hModes.GLOBAL, A2hModes.WHITELIST, A2hModes.OFF -> mode
            else -> return RootCommandResult(2, "", "invalid-mode", RootAccessStatus.COMMAND_FAILED)
        }
        return runA2hctl("set-mode $safeMode", timeoutMs = 10_000L, idempotent = true)
    }

    override suspend fun toggleMode(): RootCommandResult =
        runA2hctl("toggle-mode", timeoutMs = 10_000L, idempotent = false)

    override suspend fun apply(force: Boolean): RootCommandResult =
        runA2hctl(if (force) "apply --force" else "apply", timeoutMs = 12_000L, idempotent = true)

    override suspend fun reprobe(): RootCommandResult =
        runA2hctl("reprobe", timeoutMs = 12_000L, idempotent = true)

    override suspend fun rollback(): RootCommandResult =
        runA2hctl("rollback", timeoutMs = 12_000L, idempotent = true)

    override suspend fun probe(): RootCommandResult =
        runA2hctl("probe --json", timeoutMs = 10_000L, idempotent = true)

    override suspend fun diag(): RootCommandResult =
        runA2hctl("diag", timeoutMs = 15_000L, idempotent = true)

    override suspend fun logs(lines: Int): RootCommandResult {
        val clamped = lines.coerceIn(20, 500)
        return runA2hctl("logs --lines $clamped", timeoutMs = 8_000L, idempotent = true)
    }

    override suspend fun probeRoot(): RootCommandResult = executeSerialized("id -u", null, 5_000L, true).let { result ->
        if (result.status == RootAccessStatus.TIMEOUT || result.status == RootAccessStatus.UNAVAILABLE) {
            return@let result
        }
        if (result.exitCode == 0 && result.stdout.trim() == "0") {
            return@let result.copy(status = RootAccessStatus.GRANTED)
        }
        val detail = (result.stdout + "\n" + result.stderr).lowercase(Locale.ROOT)
        val status = if (containsDenied(detail)) RootAccessStatus.DENIED else RootAccessStatus.NOT_AUTHORIZED
        result.copy(status = status)
    }

    override fun closeCommandShell() {
        commandShell.closeWhenIdle()
    }

    override fun forceCloseCommandShell() {
        commandShell.forceClose()
    }

    private suspend fun runA2hctl(
        subcommand: String,
        stdinPayload: String? = null,
        timeoutMs: Long = 10_000L,
        idempotent: Boolean = true,
    ): RootCommandResult = executeSerialized("$A2HCTL_PATH $subcommand", stdinPayload, timeoutMs, idempotent)

    private suspend fun executeSerialized(
        command: String,
        stdinPayload: String?,
        timeoutMs: Long,
        idempotent: Boolean,
    ): RootCommandResult = commandMutex.withLock {
        withContext(Dispatchers.IO) {
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    commandShell.forceClose()
                }
            }
            try {
                commandShell.execute(
                    command = command,
                    stdinPayload = stdinPayload,
                    timeoutMs = timeoutMs,
                    retryOnStalePipe = idempotent,
                )
            } finally {
                cancelHandle?.dispose()
            }
        }
    }

    /**
     * Opens a persistent `su -c "exec /data/adb/modules/a2h_hook/bin/a2hctl watch"` stream
     * and reads newline-delimited StateSnapshot v2 JSON lines until cancelled or closed.
     *
     * Keeps `outputStream` (stdin pipe) open for the entire watch session so closing `outputStream`
     * + `inputStream` on `onStop()` / cancellation delivers immediate `POLLHUP`/`POLLERR` (<1 ms
     * self-exit in `a2hctl watch`) even when unprivileged `u0_a*` gets `EPERM` sending signals
     * to a `uid=0` root child.
     */
    override suspend fun watch(
        onConnected: () -> Unit,
        onSnapshot: (StateSnapshot) -> Unit,
    ): WatchEndReason = withContext(Dispatchers.IO) {
        var process: Process? = null
        val stderrTail = StringBuilder()
        try {
            val started = watchProcessFactory()
            process = started
            // Intentionally keep started.outputStream open until teardown in destroyQuietly().

            val errThread = Thread({
                try {
                    BufferedReader(InputStreamReader(started.errorStream, StandardCharsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            synchronized(stderrTail) {
                                if (stderrTail.length < 2048) {
                                    if (stderrTail.isNotEmpty()) stderrTail.append('\n')
                                    stderrTail.append(line)
                                }
                            }
                        }
                    }
                } catch (_: IOException) {
                }
            }, "a2h-watch-err").apply {
                isDaemon = true
                start()
            }

            // Tie coroutine cancellation directly to destroying the blocking `su` watch child
            suspendCancellableCoroutine<WatchEndReason> { cont ->
                cont.invokeOnCancellation {
                    destroyQuietly(started)
                }
                Thread({
                    var deliveredAny = false
                    try {
                        BufferedReader(InputStreamReader(started.inputStream, StandardCharsets.UTF_8)).use { reader ->
                            while (cont.isActive) {
                                val line = reader.readLine() ?: break
                                if (line.isBlank()) continue
                                val snapshot = StateJsonParser.parseStateSnapshot(line)
                                if (snapshot != null) {
                                    if (!deliveredAny) {
                                        deliveredAny = true
                                        onConnected()
                                    }
                                    onSnapshot(snapshot)
                                }
                            }
                        }
                        if (!cont.isActive) return@Thread
                        started.waitFor(500, TimeUnit.MILLISECONDS)
                        errThread.join(300)
                        val exitCode = runCatching { started.exitValue() }.getOrDefault(-1)
                        val err = synchronized(stderrTail) { stderrTail.toString() }
                        val reason = classifyWatchExit(exitCode, err, deliveredAny)
                        if (cont.isActive) cont.resume(reason)
                    } catch (e: IOException) {
                        if (cont.isActive) {
                            val err = synchronized(stderrTail) { stderrTail.toString() }
                            cont.resume(
                                classifyWatchExit(-1, err.ifBlank { e.message.orEmpty() }, deliveredAny)
                            )
                        }
                    }
                }, "a2h-watch-out").apply {
                    isDaemon = true
                    start()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val detail = (e.message ?: "").lowercase(Locale.ROOT)
            if (detail.contains("enoent") || detail.contains("cannot run program")) {
                WatchEndReason.ROOT_UNAVAILABLE
            } else {
                WatchEndReason.ERROR
            }
        } catch (_: Exception) {
            WatchEndReason.ERROR
        } finally {
            destroyQuietly(process)
        }
    }

    companion object {
        const val A2HCTL_PATH = "/data/adb/modules/a2h_hook/bin/a2hctl"
        internal const val WATCH_COMMAND = "exec $A2HCTL_PATH watch"
        private const val MAX_OUTPUT_BYTES = 512 * 1024

        /**
         * Blocking one-shot root command helper kept for fallback callers.
         */
        fun execBlocking(
            command: String,
            stdinPayload: String? = null,
            timeoutMs: Long = 10_000L,
        ): RootCommandResult {
            if (command.isBlank() || command.length > 32_768 || timeoutMs !in 1..30_000) {
                return RootCommandResult(2, "", "invalid-command-args", RootAccessStatus.COMMAND_FAILED)
            }
            var process: Process? = null
            try {
                val started = ProcessBuilder("su", "-c", "sh -c " + RootShellFramer.shellQuote(command)).start()
                process = started

                val stdout = ByteArrayOutputStream()
                val stderr = ByteArrayOutputStream()
                val outThread = Thread({ drain(started.inputStream, stdout) }, "a2h-root-out").apply {
                    isDaemon = true
                    start()
                }
                val errThread = Thread({ drain(started.errorStream, stderr) }, "a2h-root-err").apply {
                    isDaemon = true
                    start()
                }

                if (stdinPayload != null) {
                    try {
                        started.outputStream.write(stdinPayload.toByteArray(StandardCharsets.UTF_8))
                        started.outputStream.flush()
                    } catch (_: IOException) {
                    }
                }
                runCatching { started.outputStream.close() }

                val finished = started.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    started.destroy()
                    if (!started.waitFor(400, TimeUnit.MILLISECONDS)) {
                        started.destroyForcibly()
                    }
                }
                outThread.join(1000)
                errThread.join(1000)
                val complete = !outThread.isAlive && !errThread.isAlive
                if (!complete) {
                    runCatching { started.inputStream.close() }
                    runCatching { started.errorStream.close() }
                    outThread.join(400)
                    errThread.join(400)
                }

                val code = when {
                    !finished -> 124
                    !complete -> 125
                    else -> started.exitValue()
                }
                val out = String(stdout.toByteArray(), StandardCharsets.UTF_8)
                val err = String(stderr.toByteArray(), StandardCharsets.UTF_8)
                val status = classifyExitStatus(code, out, err, finished)
                return RootCommandResult(code, out, err, status)
            } catch (e: Exception) {
                destroyQuietly(process)
                if (e is InterruptedException) Thread.currentThread().interrupt()
                val detail = buildString {
                    append(e.javaClass.simpleName)
                    val msg = e.message?.trim()
                    if (!msg.isNullOrEmpty()) append(": ").append(msg)
                }
                val status = if (e is IOException) RootAccessStatus.UNAVAILABLE else RootAccessStatus.COMMAND_FAILED
                return RootCommandResult(1, "", detail, status)
            } finally {
                if (process != null) {
                    runCatching { process.inputStream.close() }
                    runCatching { process.errorStream.close() }
                    runCatching { process.outputStream.close() }
                }
            }
        }

        internal fun classifyExitStatus(
            code: Int,
            stdout: String,
            stderr: String,
            finished: Boolean,
        ): RootAccessStatus {
            if (!finished || code == 124) return RootAccessStatus.TIMEOUT
            if (code == 0) return RootAccessStatus.GRANTED
            val combined = (stdout + "\n" + stderr).lowercase(Locale.ROOT)
            return when {
                containsDenied(combined) -> RootAccessStatus.DENIED
                code == 127 || combined.contains("not found") || combined.contains("no such file") ->
                    RootAccessStatus.MODULE_MISSING
                code == 73 -> RootAccessStatus.CONFLICT
                code == 75 -> RootAccessStatus.DAEMON_UNAVAILABLE
                code == 78 -> RootAccessStatus.UNSUPPORTED
                code == 79 -> RootAccessStatus.CAPACITY_EXCEEDED
                else -> RootAccessStatus.COMMAND_FAILED
            }
        }

        private fun classifyWatchExit(exitCode: Int, stderr: String, deliveredAny: Boolean): WatchEndReason {
            val detail = stderr.lowercase(Locale.ROOT)
            return when {
                containsDenied(detail) -> WatchEndReason.ROOT_DENIED
                exitCode == 127 || detail.contains("not found") || detail.contains("no such file") ->
                    WatchEndReason.MODULE_MISSING
                exitCode == 75 || detail.contains("ctl.sock") || detail.contains("daemon") ->
                    WatchEndReason.DAEMON_UNAVAILABLE
                deliveredAny -> WatchEndReason.STREAM_EOF
                exitCode == 1 || exitCode == 13 -> WatchEndReason.ROOT_NOT_AUTHORIZED
                else -> WatchEndReason.ERROR
            }
        }

        private fun containsDenied(detail: String): Boolean =
            detail.contains("denied") ||
                detail.contains("not allowed") ||
                detail.contains("not permitted") ||
                detail.contains("permission") ||
                detail.contains("拒绝") ||
                detail.contains("未授权")

        internal fun destroyQuietly(process: Process?) {
            if (process == null) return
            runCatching { process.outputStream.close() }
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
            runCatching { process.destroy() }
            runCatching {
                if (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                }
            }
        }

        private fun drain(input: InputStream, output: ByteArrayOutputStream) {
            val buffer = ByteArray(4096)
            var remaining = MAX_OUTPUT_BYTES
            try {
                input.use { stream ->
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        if (remaining > 0) {
                            val stored = minOf(count, remaining)
                            output.write(buffer, 0, stored)
                            remaining -= stored
                        }
                    }
                }
            } catch (_: IOException) {
            }
        }
    }
}
