package dev.codeforge.ide.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Message
import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.codeforge.ide.BuildConfig
import dev.codeforge.ide.core.AppSettings
import dev.codeforge.ide.core.CodeServerManager
import dev.codeforge.ide.core.CodeServerManager.Status
import dev.codeforge.ide.core.Env
import dev.codeforge.ide.editor.Workspace
import dev.codeforge.ide.terminal.ModifierKeys
import java.io.File

/** Holds the single VS Code WebView so switching tabs doesn't reload the workbench. */
private object VsCodeWeb {
    var view: CfWebView? = null
    var loadedUrl: String? = null
    val mods = ModifierKeys()
    var fileCallback: ValueCallback<Array<Uri>>? = null
}

private fun isLocal(uri: Uri?): Boolean = uri?.host == "127.0.0.1" || uri?.host == "localhost"

/** Full VS Code (code-server) in a WebView, sharing the workspace and Linux environment with Native mode. */
@Composable
fun VsCodeScreen(modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val status by CodeServerManager.status.collectAsState()
    val prefs by AppSettings.state.collectAsState()
    val folder = Workspace.active?.file?.parentFile ?: Env.projects

    LaunchedEffect(Unit) {
        CodeServerManager.refreshInstalled()
        if (CodeServerManager.status.value == Status.Stopped) CodeServerManager.start(folder)
    }

    Column(modifier.fillMaxSize().background(c.surface)) {
        Row(
            Modifier.fillMaxWidth().height(40.dp).background(c.surfaceContainerLowest).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { AppSettings.update { it.copy(vscodeMode = false) } }) { Text("◀ Native") }
            Text(
                when (val s = status) {
                    is Status.Running -> "VS Code · :${s.port}"
                    Status.Starting -> "Starting VS Code…"
                    Status.Installing -> "Installing…"
                    else -> "VS Code"
                },
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
            )
            if (status is Status.Running) {
                TextButton(onClick = { AppSettings.update { it.copy(vscodeZoom = (it.vscodeZoom - 10).coerceAtLeast(50)) } }) { Text("A−") }
                TextButton(onClick = { AppSettings.update { it.copy(vscodeZoom = (it.vscodeZoom + 10).coerceAtMost(200)) } }) { Text("A+") }
                TextButton(onClick = { AppSettings.update { it.copy(vscodeExtraKeys = !it.vscodeExtraKeys) } }) {
                    Text(if (prefs.vscodeExtraKeys) "Keys ▾" else "Keys ▸")
                }
                TextButton(onClick = { CodeServerManager.stop() }) { Text("Stop", color = c.error) }
            }
        }
        when (val s = status) {
            is Status.Running -> {
                Box(Modifier.weight(1f).fillMaxWidth()) { VsCodeWebView(s.url, prefs.vscodeZoom) }
                if (prefs.vscodeExtraKeys) VsCodeKeys()
            }
            Status.NotInstalled -> SetupCard(
                "Full VS Code (code-server) isn't installed",
                "Installs Node.js, build tools and code-server into the Linux environment (about 400 MB, needs " +
                    "internet once; 5–15 minutes on a phone). Extensions come from Open VSX. Microsoft-only " +
                    "extensions (Pylance, GitHub Copilot) are not available outside official VS Code.",
                "Install code-server",
            ) { CodeServerManager.install() }
            Status.Stopped -> SetupCard("VS Code server is stopped", "Starts code-server on this device (127.0.0.1 only).", "Start") {
                CodeServerManager.start(folder)
            }
            Status.Installing, Status.Starting -> LogPanel(progress = true)
            is Status.Error -> {
                SetupCard("Something went wrong", s.message, "Try again") {
                    if (CodeServerManager.isInstalled) CodeServerManager.start(folder) else CodeServerManager.install()
                }
                LogPanel(progress = false)
            }
        }
    }
}

@Composable
private fun SetupCard(title: String, body: String, action: String, onAction: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(20.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(body, fontSize = 13.sp, color = c.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onAction) { Text(action) }
            OutlinedButton(onClick = { AppSettings.update { it.copy(vscodeMode = false) } }) { Text("Use Native mode") }
        }
    }
}

@Composable
private fun LogPanel(progress: Boolean) {
    val c = MaterialTheme.colorScheme
    val lines by CodeServerManager.log.collectAsState()
    val state = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) state.scrollToItem(lines.lastIndex) }
    Column(Modifier.fillMaxSize()) {
        if (progress) LinearProgressIndicator(Modifier.fillMaxWidth())
        SelectionContainer {
            LazyColumn(state = state, modifier = Modifier.fillMaxSize().background(c.surfaceContainerLowest).padding(8.dp)) {
                items(lines.size) { i -> Text(lines[i], fontFamily = Mono, fontSize = 11.sp, color = c.onSurfaceVariant) }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun VsCodeWebView(url: String, zoom: Int) {
    val context = LocalContext.current
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        VsCodeWeb.fileCallback?.onReceiveValue(uris.toTypedArray())
        VsCodeWeb.fileCallback = null
    }

    fun openExternal(uri: Uri) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { UiState.snack("No app can open $uri") }
    }

    val web = remember {
        VsCodeWeb.view ?: CfWebView(context, VsCodeWeb.mods).also { w ->
            WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
            w.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                @Suppress("DEPRECATION")
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
            }
            w.isFocusable = true
            w.isFocusableInTouchMode = true
            w.webViewClient = object : WebViewClient() {
                // Keep the local server inside the WebView; send everything else (OAuth logins, docs)
                // to the browser. Auth callbacks to http://localhost:<port> reach CLIs in PRoot because
                // the Linux environment shares the phone's network.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (isLocal(request.url)) return false
                    openExternal(request.url)
                    return true
                }
            }
            w.webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                    VsCodeWeb.fileCallback?.onReceiveValue(null)
                    VsCodeWeb.fileCallback = callback
                    return runCatching { chooser.launch(arrayOf("*/*")); true }.getOrElse { VsCodeWeb.fileCallback = null; false }
                }

                override fun onPermissionRequest(request: PermissionRequest) {
                    // Only the local server may use clipboard and similar web permissions.
                    if (isLocal(request.origin)) request.grant(request.resources) else request.deny()
                }

                override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                    // window.open(): capture the target URL with a throwaway WebView, then route it.
                    val tmp = WebView(view.context)
                    tmp.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                            if (isLocal(r.url)) view.loadUrl(r.url.toString()) else openExternal(r.url)
                            v.destroy()
                            return true
                        }
                    }
                    (resultMsg.obj as WebView.WebViewTransport).webView = tmp
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Log.w("VsCodeWeb", "${m.message()} @${m.sourceId()}:${m.lineNumber()}")
                    return true
                }
            }
            VsCodeWeb.view = w
        }
    }
    DisposableEffect(Unit) { onDispose { (web.parent as? ViewGroup)?.removeView(web) } }
    BackHandler { web.sendKey(KeyEvent.KEYCODE_ESCAPE) } // close VS Code menus instead of leaving the app
    LaunchedEffect(zoom) { web.settings.textZoom = zoom }
    AndroidView(
        factory = { (web.parent as? ViewGroup)?.removeView(web); web },
        update = { w ->
            if (VsCodeWeb.loadedUrl != url) {
                VsCodeWeb.loadedUrl = url
                w.loadUrl(url)
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/** Extra-keys bar for touchscreens; CTRL/ALT are sticky and also apply to the next soft-keyboard character. */
@Composable
private fun VsCodeKeys() {
    val mods = VsCodeWeb.mods
    val web = VsCodeWeb.view ?: return
    val ctrlShift = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
    ) {
        KeyCap("Esc") { web.sendKey(KeyEvent.KEYCODE_ESCAPE) }
        KeyCap("Tab") { web.sendKey(KeyEvent.KEYCODE_TAB) }
        KeyCap("Ctrl", active = mods.ctrl) { mods.ctrl = !mods.ctrl }
        KeyCap("Alt", active = mods.alt) { mods.alt = !mods.alt }
        KeyCap("⌘P") { web.sendKey(KeyEvent.KEYCODE_P, ctrlShift) }
        KeyCap("Save") { web.sendKey(KeyEvent.KEYCODE_S, ctrl) }
        KeyCap("Term") { web.sendKey(KeyEvent.KEYCODE_GRAVE, ctrl) }
        KeyCap("←") { web.sendKey(KeyEvent.KEYCODE_DPAD_LEFT) }
        KeyCap("↑") { web.sendKey(KeyEvent.KEYCODE_DPAD_UP) }
        KeyCap("↓") { web.sendKey(KeyEvent.KEYCODE_DPAD_DOWN) }
        KeyCap("→") { web.sendKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
        for (ch in listOf('{', '}', '(', ')', '[', ']', ';', '/', '|')) KeyCap(ch.toString()) { web.sendChar(ch) }
    }
}
