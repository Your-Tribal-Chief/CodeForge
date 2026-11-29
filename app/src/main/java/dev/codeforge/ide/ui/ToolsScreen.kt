package dev.codeforge.ide.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.codeforge.ide.core.AppSettings
import dev.codeforge.ide.core.Bootstrap
import dev.codeforge.ide.core.CodeServerManager
import dev.codeforge.ide.core.CodeServerManager.Status
import dev.codeforge.ide.core.Env
import dev.codeforge.ide.core.Extensions
import dev.codeforge.ide.core.Toolchain
import dev.codeforge.ide.core.Toolchains
import dev.codeforge.ide.core.VsxExtension
import dev.codeforge.ide.terminal.TerminalHub
import kotlinx.coroutines.launch

/** Tools hub: VS Code server, toolchains, language servers, AI agents, Open VSX extensions. Everything real, status read from disk. */
@Composable
fun ToolsScreen(modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var removeRequest by remember { mutableStateOf<Toolchain?>(null) }
    val server by CodeServerManager.status.collectAsState()
    val installedExt by CodeServerManager.extensions.collectAsState()
    val busyExt by CodeServerManager.busyExtension.collectAsState()
    val taskVersion = TerminalHub.tabs.count { it.finished }

    val vsix = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            UiState.snack("Installing .vsix…")
            val err = CodeServerManager.sideloadVsix(uri)
            UiState.snack(err?.let { "Sideload failed: ${it.take(200)}" } ?: "Extension installed. Reload VS Code to activate it.")
        }
    }

    LaunchedEffect(taskVersion) {
        checking = true
        CodeServerManager.refreshInstalled()
        Toolchains.refreshVersions()
        CodeServerManager.refreshExtensions()
        checking = false
    }

    LazyColumn(modifier.fillMaxSize().background(c.background), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.fillMaxWidth().background(c.surfaceContainerLowest).padding(16.dp)) {
                Text("Tools", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Alpine Linux ${Bootstrap.alpineVersion} (${Env.abi}). Everything installs from official repositories " +
                        "(Alpine, npm, Open VSX) over HTTPS; installs need internet once and then work offline.",
                    fontSize = 13.sp, color = c.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { Actions.upgradeAll() }) { Text("Update packages") }
                    OutlinedButton(onClick = { Actions.openTerminalAt(Env.home) }) { Text("Terminal") }
                }
                if (checking) Text("Checking installed versions…", fontSize = 12.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        }

        item { Section("Full VS Code (code-server)") }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                val text = when (val s = server) {
                    Status.NotInstalled -> "Not installed · Node.js + code-server, about 400 MB"
                    Status.Installing -> "Installing… (log in the Code tab, VS Code mode)"
                    Status.Stopped -> "Installed · stopped"
                    Status.Starting -> "Starting…"
                    is Status.Running -> "Running at ${s.url}"
                    is Status.Error -> s.message
                }
                Text(text, fontFamily = Mono, fontSize = 12.sp, color = if (server is Status.Running) Palette.Ok else c.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (server) {
                        Status.NotInstalled, is Status.Error -> Button(onClick = {
                            CodeServerManager.install()
                            AppSettings.update { it.copy(vscodeMode = true) }
                            UiState.dest = Dest.CODE
                        }, shape = RoundedCornerShape(8.dp)) { Text(if (CodeServerManager.isInstalled) "Reinstall" else "Install") }
                        else -> {}
                    }
                    if (CodeServerManager.isInstalled || server is Status.Running) {
                        Button(onClick = { AppSettings.update { it.copy(vscodeMode = true) }; UiState.dest = Dest.CODE },
                            shape = RoundedCornerShape(8.dp)) { Text("Open VS Code") }
                    }
                    if (server is Status.Running) OutlinedButton(onClick = { CodeServerManager.stop() }) { Text("Stop") }
                }
            }
        }

        for (cat in Toolchains.categories) {
            item(key = "cat:$cat") { Section(cat) }
            items(Toolchains.all.filter { it.category == cat }, key = { it.id }) { t ->
                ToolchainRow(t, onRemove = { removeRequest = t })
            }
        }

        item { Section("VS Code extensions (Open VSX)") }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(
                    if (CodeServerManager.isInstalled) "Installed into code-server. You can also browse the full marketplace from VS Code's Extensions view."
                    else "Install code-server first; extensions run in its extension host.",
                    fontSize = 12.sp, color = c.onSurfaceVariant,
                )
                OutlinedButton(
                    enabled = CodeServerManager.isInstalled,
                    onClick = { vsix.launch(arrayOf("application/octet-stream", "application/zip", "application/vsix", "*/*")) },
                    modifier = Modifier.padding(top = 6.dp),
                ) { Text("Sideload .vsix file…") }
            }
        }
        items(Extensions.popular, key = { "ext:" + it.id }) { e ->
            ExtensionRow(e, installed = e.id.lowercase() in installedExt, busy = busyExt == e.id, enabled = CodeServerManager.isInstalled && busyExt == null) {
                scope.launch {
                    val err = CodeServerManager.installExtension(e.id)
                    UiState.snack(err?.let { "${e.name}: ${it.take(200)}" } ?: "${e.name} installed. Reload VS Code to activate it.")
                }
            }
        }
        item {
            Text(
                "Not available: Pylance, GitHub Copilot and Microsoft C/C++ IntelliSense are licensed only for official VS Code and " +
                    "aren't on Open VSX. Use basedpyright, Cline/Roo Code or the AI CLIs above, and clangd instead.",
                fontSize = 12.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(16.dp),
            )
        }
    }

    removeRequest?.let { t ->
        ConfirmDialog(
            title = "Remove ${t.name}?",
            message = "Its packages are uninstalled from the Linux environment. Your project files are not touched.",
            confirmLabel = "Remove", destructive = true, onDismiss = { removeRequest = null },
        ) {
            removeRequest = null
            Actions.remove(t)
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 2.dp))
}

@Composable
private fun ToolchainRow(t: Toolchain, onRemove: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val installed = Toolchains.isInstalled(t)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.name, fontSize = 15.sp, color = c.onBackground)
                Text(t.languages, fontSize = 12.sp, color = c.onSurfaceVariant)
            }
            if (installed) {
                TextButton(onClick = { Actions.install(t) }) { Text("Update") }
                TextButton(onClick = onRemove) { Text("Remove", color = c.onSurfaceVariant) }
            } else {
                Button(onClick = { Actions.install(t) }, shape = RoundedCornerShape(8.dp)) { Text("Install") }
            }
        }
        Text(
            if (installed) Toolchains.versions[t.id] ?: "Installed" else "Not installed",
            fontFamily = Mono, fontSize = 11.sp, color = if (installed) Palette.Ok else c.onSurfaceVariant,
        )
    }
    HorizontalDivider(color = c.outlineVariant)
}

@Composable
private fun ExtensionRow(e: VsxExtension, installed: Boolean, busy: Boolean, enabled: Boolean, onInstall: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(e.name, fontSize = 15.sp, color = c.onBackground)
            Text(e.id, fontFamily = Mono, fontSize = 11.sp, color = c.onSurfaceVariant)
            Text(e.note, fontSize = 12.sp, color = c.onSurfaceVariant)
        }
        when {
            busy -> Text("Installing…", fontSize = 12.sp, color = c.primary)
            installed -> Text("Installed", fontSize = 12.sp, color = Palette.Ok)
            else -> Button(enabled = enabled, onClick = onInstall, shape = RoundedCornerShape(8.dp)) { Text("Install") }
        }
    }
    HorizontalDivider(color = c.outlineVariant)
}
