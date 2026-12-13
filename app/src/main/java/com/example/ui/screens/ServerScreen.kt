package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.example.R
import com.example.data.db.ServerLogEntity
import com.example.data.prefs.RuntimePreferences
import com.example.engine.RuntimeStatus
import com.example.security.ApiKeyStatus
import com.example.server.ServerState
import com.example.ui.components.MonoTag
import com.example.ui.components.SectionTitle
import com.example.ui.components.StatusPill
import com.example.ui.theme.AmberTertiary
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldOk
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ServerScreen(
    serverState: ServerState,
    runtime: RuntimeStatus,
    prefs: RuntimePreferences,
    apiKeyStatus: ApiKeyStatus,
    logs: List<ServerLogEntity>,
    onToggleServer: () -> Unit,
    onUpdateServerSettings: (Int, Boolean, Boolean) -> Unit,
    onRevealKeyAfterAuth: () -> String?,
    onRegenerateKey: () -> String,
    onRevokeKey: () -> Unit,
    onClearLogs: () -> Unit,
    onPostMessage: (String) -> Unit
) {
    val context = LocalContext.current
    var portInput by remember(prefs.serverPort) { mutableStateOf(prefs.serverPort.toString()) }
    var revealedKey by remember { mutableStateOf<String?>(null) }
    var showNoLockFallbackDialog by remember { mutableStateOf(false) }
    var confirmRevokeDialog by remember { mutableStateOf(false) }

    fun authenticateAndReveal() {
        if (revealedKey != null) {
            revealedKey = null
            return
        }
        val activity = context as? FragmentActivity
        if (activity == null) {
            revealedKey = onRevealKeyAfterAuth()
            return
        }
        val bm = BiometricManager.from(activity)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (bm.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS) {
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        revealedKey = onRevealKeyAfterAuth()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        onPostMessage("Authentication canceled: $errString")
                    }
                }
            )
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(context.getString(R.string.biometric_reveal_title))
                .setSubtitle(context.getString(R.string.biometric_reveal_subtitle))
                .setAllowedAuthenticators(authenticators)
                .build()
            prompt.authenticate(info)
        } else {
            showNoLockFallbackDialog = true
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            SectionTitle(
                title = "Local API Server",
                subtitle = "OpenAI-compatible inference endpoints backed by active llama.cpp runtime"
            )
        }

        // Server Status & Start/Stop Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(
                    1.dp,
                    if (serverState.isRunning) EmeraldOk.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (serverState.isRunning) "Listening on ${serverState.bindAddress}:${serverState.port}" else "Server Stopped",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = serverState.displayBaseUrl,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (serverState.isRunning) CyanPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill(
                            label = if (serverState.isRunning) "RUNNING" else "STOPPED",
                            color = if (serverState.isRunning) EmeraldOk else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Text(
                        text = "Active Chat Model: ${runtime.activeChatModel?.name ?: "Auto-loads on request"} • " +
                            "Embedding: ${runtime.activeEmbeddingModel?.name ?: "On-demand"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MonoTag("GET /v1/models")
                        MonoTag("POST /v1/chat/completions")
                        MonoTag("POST /v1/embeddings")
                    }

                    Button(
                        onClick = onToggleServer,
                        colors = if (serverState.isRunning) {
                            ButtonDefaults.buttonColors(containerColor = CoralError)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_start_stop_button")
                    ) {
                        Icon(
                            imageVector = if (serverState.isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (serverState.isRunning) "Stop API Server" else "Start API Server")
                    }
                }
            }
        }

        // API Key Security Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Key, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Bearer API Key (Keystore AES-256)", style = MaterialTheme.typography.titleSmall)
                        }
                        MonoTag("${apiKeyStatus.keyBitLength}-bit")
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = revealedKey ?: apiKeyStatus.maskedPreview,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (revealedKey != null) EmeraldOk else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = { authenticateAndReveal() },
                            enabled = apiKeyStatus.hasKey,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("reveal_api_key_button")
                        ) {
                            Icon(
                                imageVector = if (revealedKey != null) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (revealedKey != null) "Hide" else "Reveal")
                        }
                        OutlinedButton(
                            onClick = {
                                val key = revealedKey ?: onRevealKeyAfterAuth()
                                if (key != null) {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Sae API Key", key))
                                    onPostMessage("Copied Bearer API key to clipboard")
                                }
                            },
                            enabled = apiKeyStatus.hasKey,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("copy_api_key_button")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                revealedKey = onRegenerateKey()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("regenerate_api_key_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Regenerate")
                        }
                        OutlinedButton(
                            onClick = { confirmRevokeDialog = true },
                            enabled = apiKeyStatus.hasKey,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("revoke_api_key_button")
                        ) {
                            Text("Revoke", color = CoralError)
                        }
                    }
                }
            }
        }

        // Network & SaeCore Binding Config
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Network & Auth Settings", style = MaterialTheme.typography.titleSmall)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Port (default 1515)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val parsed = portInput.toIntOrNull()?.coerceIn(1024, 65535) ?: 1515
                                portInput = parsed.toString()
                                onUpdateServerSettings(parsed, prefs.lanAccessEnabled, prefs.apiAuthEnabled)
                                onPostMessage("Updated server port to $parsed")
                            }
                        ) { Text("Apply") }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Require Bearer Authentication", style = MaterialTheme.typography.bodyMedium)
                            Text("Reject requests without Authorization: Bearer <key>", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = prefs.apiAuthEnabled,
                            onCheckedChange = {
                                onUpdateServerSettings(prefs.serverPort, prefs.lanAccessEnabled, it)
                            },
                            modifier = Modifier.testTag("server_auth_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Expose on Trusted LAN (0.0.0.0)", style = MaterialTheme.typography.bodyMedium)
                            Text("Default is localhost 127.0.0.1 only", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = prefs.lanAccessEnabled,
                            onCheckedChange = { enabled ->
                                val forceAuth = if (enabled) true else prefs.apiAuthEnabled
                                onUpdateServerSettings(prefs.serverPort, enabled, forceAuth)
                            },
                            modifier = Modifier.testTag("server_lan_switch")
                        )
                    }

                    if (prefs.lanAccessEnabled) {
                        Surface(
                            color = AmberTertiary.copy(alpha = 0.12f),
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, AmberTertiary.copy(alpha = 0.4f))
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = AmberTertiary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "LAN access enabled: devices on the same network can reach ${serverState.displayBaseUrl}. Keep Bearer auth ON.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmberTertiary
                                )
                            }
                        }
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("Project Sae Integration (SaeCore -> Sae Model Studio)", style = MaterialTheme.typography.labelMedium, color = CyanPrimary)
                            Text(
                                text = "Base URL: http://127.0.0.1:${prefs.serverPort}/v1\nHeader: Authorization: Bearer <your-key>\nSaeCore host target: 127.0.0.1:9696",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Request & Error Logs
        item {
            SectionTitle(
                title = "Request & Error Logs (${logs.size})",
                subtitle = "API keys are never recorded in logs",
                trailing = {
                    if (logs.isNotEmpty()) {
                        TextButton(onClick = onClearLogs) { Text("Clear") }
                    }
                }
            )
        }

        if (logs.isEmpty()) {
            item {
                Text(
                    text = "No HTTP server requests recorded yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(logs, key = { it.id }) { log ->
                val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${log.method} ${log.path}",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${timeFmt.format(Date(log.timestamp))} • ${log.summary}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        MonoTag(
                            text = "${log.statusCode} (${log.durationMs}ms)",
                            contentColor = if (log.isError) CoralError else EmeraldOk
                        )
                    }
                }
            }
        }
    }

    if (showNoLockFallbackDialog) {
        AlertDialog(
            onDismissRequest = { showNoLockFallbackDialog = false },
            title = { Text("Device Lock Not Set") },
            text = {
                Text("No PIN, pattern, or biometric lock is configured on this device. Reveal API key anyway? Enable a device screen lock in Android Settings for stronger protection.")
            },
            confirmButton = {
                Button(onClick = {
                    revealedKey = onRevealKeyAfterAuth()
                    showNoLockFallbackDialog = false
                }) { Text("Reveal Key") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showNoLockFallbackDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (confirmRevokeDialog) {
        AlertDialog(
            onDismissRequest = { confirmRevokeDialog = false },
            title = { Text("Revoke API Key?") },
            text = { Text("SaeCore and any connected clients will immediately receive 401 Unauthorized until you regenerate a new key.") },
            confirmButton = {
                Button(
                    onClick = {
                        revealedKey = null
                        onRevokeKey()
                        confirmRevokeDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralError)
                ) { Text("Revoke Key") }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmRevokeDialog = false }) { Text("Cancel") }
            }
        )
    }
}
