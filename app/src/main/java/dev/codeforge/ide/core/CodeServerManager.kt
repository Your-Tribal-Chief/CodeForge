package dev.codeforge.ide.core

import android.util.Log
import dev.codeforge.ide.terminal.TerminalService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import kotlin.concurrent.thread

/**
 * Installs, starts, health-checks and stops code-server inside the PRoot Alpine environment.
 * The server binds to 127.0.0.1 only, with --auth none (nothing off-device can reach it).
 * While installing or running, [TerminalService] keeps the app in the foreground.
 */
object CodeServerManager {
    private const val TAG = "CodeServer"
    private const val GALLERY =
        """{"serviceUrl":"https://open-vsx.org/vscode/gallery","itemUrl":"https://open-vsx.org/vscode/item"}"""
    private const val MAX_LOG_LINES = 400

    sealed interface Status {
        data object NotInstalled : Status
        data object Installing : Status
        data object Stopped : Status
        data object Starting : Status
        data class Running(val url: String, val port: Int) : Status
        data class Error(val message: String) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.NotInstalled)
    val status: StateFlow<Status> = _status
    private val _log = MutableStateFlow<List<String>>(emptyList())
    /** Live install/startup log (last [MAX_LOG_LINES] lines). */
    val log: StateFlow<List<String>> = _log
    private val _extensions = MutableStateFlow<Set<String>>(emptySet())
    /** Lower-cased ids of extensions installed in code-server. */
    val extensions: StateFlow<Set<String>> = _extensions
    private val _busyExtension = MutableStateFlow<String?>(null)
    val busyExtension: StateFlow<String?> = _busyExtension

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    @Volatile private var process: Process? = null
    private var watchdog: Job? = null

    val isInstalled: Boolean
        get() = listOf("usr/local/bin/code-server", "usr/bin/code-server", "opt/code-server/bin/code-server")
            .any { Env.lexists(File(Env.rootfs, it)) }

    /** True while code-server is installing, starting or running (keeps the foreground service up). */
    val isActive: Boolean
        get() = when (_status.value) {
            Status.Installing, Status.Starting, is Status.Running -> true
            else -> false
        }

    fun refreshInstalled() {
        val s = _status.value
        if (s is Status.NotInstalled || s is Status.Stopped || s is Status.Error) {
            _status.value = if (isInstalled) Status.Stopped else Status.NotInstalled
        }
    }

    private fun appendLog(line: String) {
        val l = _log.value
        _log.value = (if (l.size >= MAX_LOG_LINES) l.drop(l.size - MAX_LOG_LINES + 1) else l) + line
    }

    private fun setStatus(s: Status) {
        _status.value = s
        TerminalService.sync(Env.app)
    }

    /** Starts a guest process with merged stdout/stderr streamed into the log. */
    private fun spawn(script: String, cwdGuest: String = "/root"): Process {
        val pb = ProcessBuilder(*Proot.argv(cwdGuest, listOf("/bin/sh", "-c", script)))
        val env = pb.environment()
        env.clear()
        for (kv in Proot.hostEnv()) {
            val i = kv.indexOf('=')
            env[kv.substring(0, i)] = kv.substring(i + 1)
        }
        pb.directory(Env.app.filesDir).redirectErrorStream(true)
        val p = pb.start()
        thread(isDaemon = true, name = "code-server-log") {
            runCatching { p.inputStream.bufferedReader().forEachLine { appendLog(it.take(500)) } }
        }
        return p
    }

    fun install() {
        scope.launch {
            lock.withLock {
                if (_status.value == Status.Installing) return@withLock
                _log.value = emptyList()
                setStatus(Status.Installing)
                val script = Env.app.assets.open("scripts/install-code-server.sh").bufferedReader().use { it.readText() }
                val f = File(Env.rootfs, "tmp/install-code-server.sh")
                f.parentFile?.mkdirs()
                f.writeText(script)
                val p = spawn("sh /tmp/install-code-server.sh")
                process = p
                val code = p.waitFor()
                process = null
                setStatus(
                    if (code == 0 && isInstalled) Status.Stopped
                    else Status.Error("Installing code-server failed (exit $code). See the log below."),
                )
            }
            if (_status.value == Status.Stopped) refreshExtensions()
        }
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun healthy(port: Int): Boolean = try {
        val c = URL("http://127.0.0.1:$port/healthz").openConnection() as HttpURLConnection
        c.connectTimeout = 1500
        c.readTimeout = 1500
        val ok = c.responseCode == 200
        c.disconnect()
        ok
    } catch (e: Exception) {
        false
    }

    /** Starts code-server on a free loopback port, opening [folder]. Restarts if already running. */
    fun start(folder: File) {
        scope.launch {
            lock.withLock {
                if (!isInstalled) {
                    setStatus(Status.NotInstalled)
                    return@withLock
                }
                stopLocked()
                _log.value = emptyList()
                setStatus(Status.Starting)
                val port = freePort()
                val dataDir = "/root/.local/share/code-server"
                val cmd = "export EXTENSIONS_GALLERY=${FileOps.shQuote(GALLERY)}; " +
                    "exec code-server --bind-addr 127.0.0.1:$port --auth none --disable-telemetry " +
                    "--disable-update-check --disable-workspace-trust --user-data-dir $dataDir " +
                    FileOps.shQuote(Env.toGuest(folder))
                val p = spawn(cmd)
                process = p
                // Wait up to 3 minutes: the first start on a phone is slow.
                val deadline = System.currentTimeMillis() + 180_000
                while (System.currentTimeMillis() < deadline) {
                    if (!p.isAlive) break
                    if (healthy(port)) {
                        setStatus(Status.Running("http://127.0.0.1:$port/", port))
                        watch(p, port)
                        return@withLock
                    }
                    delay(700)
                }
                val exited = !p.isAlive
                stopLocked()
                setStatus(
                    Status.Error(
                        if (exited) "code-server exited during startup. See the log below."
                        else "code-server didn't answer on port $port within 3 minutes.",
                    ),
                )
            }
        }
    }

    /** Reports an error if the server dies on its own. */
    private fun watch(p: Process, port: Int) {
        watchdog?.cancel()
        watchdog = scope.launch {
            val code = withContext(Dispatchers.IO) { p.waitFor() }
            if (process === p) {
                process = null
                setStatus(Status.Error("code-server on port $port stopped unexpectedly (exit $code)."))
            }
        }
    }

    fun stop() {
        scope.launch { lock.withLock { stopLocked(); setStatus(if (isInstalled) Status.Stopped else Status.NotInstalled) } }
    }

    private suspend fun stopLocked() {
        watchdog?.cancel()
        watchdog = null
        val p = process
        process = null
        p?.destroy()
        // proot's ptrace'd children can outlive a killed proot; make sure no server is left listening.
        // "[c]ode-server" matches the server but not this pkill command line itself.
        Proot.exec("pkill -f '[c]ode-server' >/dev/null 2>&1; true", timeoutMs = 10_000)
        p?.destroyForcibly()
    }

    suspend fun refreshExtensions() {
        if (!isInstalled) return
        val r = Proot.exec("code-server --list-extensions 2>/dev/null", timeoutMs = 60_000)
        if (r.exitCode == 0) {
            _extensions.value = r.output.lines().map { it.trim().lowercase() }.filter { it.contains('.') }.toSet()
        }
    }

    /**
     * Installs an extension from Open VSX by id, or from a .vsix path inside the guest.
     * Returns null on success, or the error output.
     */
    suspend fun installExtension(idOrGuestVsix: String): String? {
        if (!isInstalled) return "Install code-server first."
        _busyExtension.value = idOrGuestVsix
        try {
            val r = Proot.exec(
                "export EXTENSIONS_GALLERY=${FileOps.shQuote(GALLERY)}; " +
                    "code-server --user-data-dir /root/.local/share/code-server --install-extension ${FileOps.shQuote(idOrGuestVsix)} --force",
                timeoutMs = 10 * 60_000,
            )
            r.output.lines().filter { it.isNotBlank() }.forEach { appendLog(it) }
            refreshExtensions()
            return if (r.exitCode == 0) null else r.output.trim().takeLast(800).ifEmpty { "exit ${r.exitCode}" }
        } finally {
            _busyExtension.value = null
        }
    }

    /** Copies a picked .vsix (SAF Uri) into the guest and installs it. */
    suspend fun sideloadVsix(uri: android.net.Uri): String? = withContext(Dispatchers.IO) {
        val dest = File(Env.rootfs, "tmp/sideload-${System.currentTimeMillis()}.vsix")
        try {
            Env.app.contentResolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
                ?: return@withContext "Couldn't read the selected file."
            installExtension(Env.toGuest(dest))
        } catch (e: Exception) {
            Log.w(TAG, "sideload failed", e)
            e.message ?: "Sideload failed"
        } finally {
            dest.delete()
        }
    }
}
