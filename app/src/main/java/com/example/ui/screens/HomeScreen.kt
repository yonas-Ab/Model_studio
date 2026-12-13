package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScatterPlot
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.DownloadRecordEntity
import com.example.data.prefs.RuntimePreferences
import com.example.engine.DeviceResourceMonitor
import com.example.engine.DeviceResourceSnapshot
import com.example.engine.ModelLoadPhase
import com.example.engine.RuntimeStatus
import com.example.server.ServerState
import com.example.ui.components.MonoTag
import com.example.ui.components.ResourceMeterBar
import com.example.ui.components.SectionTitle
import com.example.ui.components.StatusPill
import com.example.ui.components.phaseColor
import com.example.ui.theme.AmberTertiary
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldOk
import com.example.ui.theme.VioletSecondary

@Composable
fun HomeScreen(
    runtime: RuntimeStatus,
    server: ServerState,
    resources: DeviceResourceSnapshot?,
    prefs: RuntimePreferences,
    downloads: List<DownloadRecordEntity>,
    onNavigateModels: () -> Unit,
    onNavigateChat: () -> Unit,
    onNavigateLora: () -> Unit,
    onNavigateEmbeddings: () -> Unit,
    onNavigateServer: () -> Unit,
    onNavigateSettings: () -> Unit,
    onUnloadChatModel: () -> Unit,
    onToggleServer: () -> Unit
) {
    var showDiagnostics by remember { mutableStateOf(false) }
    val activeDownloads = downloads.count { it.status == "DOWNLOADING" || it.status == "QUEUED" }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Brand Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SAE MODEL STUDIO",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "llama.cpp ARM64 • ${runtime.activeBackends}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                StatusPill(
                    label = if (server.isRunning) "API :${server.port}" else "API OFF",
                    color = if (server.isRunning) EmeraldOk else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Active Model & Quick Controls Card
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Active Inference Runtime",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        StatusPill(
                            label = runtime.chatModelPhase.name,
                            color = phaseColor(runtime.chatModelPhase.name)
                        )
                    }

                    val activeModel = runtime.activeChatModel
                    if (activeModel != null) {
                        Text(
                            text = activeModel.name,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MonoTag(activeModel.architecture)
                            MonoTag(activeModel.quantization)
                            MonoTag("ctx ${runtime.actualContextSize}")
                            MonoTag(DeviceResourceMonitor.formatBytes(activeModel.sizeBytes))
                        }
                        if (runtime.activeLoraCount > 0) {
                            Text(
                                text = "LoRA: ${runtime.activeLoraSummary}",
                                style = MaterialTheme.typography.bodySmall,
                                color = VioletSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Text(
                            text = "No conversational model loaded",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Import or download a quantized GGUF (Q4_K_M recommended for 4 GB RAM) to run local chat or serve OpenAI API endpoints.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = if (activeModel != null) onNavigateChat else onNavigateModels,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_primary_action_button")
                        ) {
                            Icon(
                                imageVector = if (activeModel != null) Icons.AutoMirrored.Filled.Chat else Icons.Default.Storage,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (activeModel != null) "Open Chat" else "Browse Models")
                        }
                        if (activeModel != null && runtime.chatModelPhase == ModelLoadPhase.LOADED) {
                            OutlinedButton(
                                onClick = onUnloadChatModel,
                                modifier = Modifier.testTag("home_unload_model_button")
                            ) {
                                Text("Unload")
                            }
                        }
                    }
                }
            }
        }

        // Local API Server Quick Bar
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Local API Server (SaeCore Host)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (server.isRunning) server.displayBaseUrl else "Stopped • http://127.0.0.1:${prefs.serverPort}/v1",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (server.isRunning) CyanPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onToggleServer,
                        colors = if (server.isRunning) {
                            ButtonDefaults.buttonColors(containerColor = CoralError, contentColor = MaterialTheme.colorScheme.onError)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.testTag("home_toggle_server_button")
                    ) {
                        Icon(
                            imageVector = if (server.isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = if (server.isRunning) "Stop Server" else "Start Server",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (server.isRunning) "Stop" else "Start")
                    }
                }
            }
        }

        // Physical Memory & Performance Telemetry
        item {
            SectionTitle(
                title = "System & Runtime Telemetry",
                subtitle = resources?.let { "${it.deviceModel} • ${it.cpuCores} cores (${prefs.threads} inference threads)" }
            )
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
                    if (resources != null) {
                        val usedPhys = (resources.physicalTotalBytes - resources.physicalAvailableBytes).coerceAtLeast(0L)
                        val physFrac = if (resources.physicalTotalBytes > 0L) {
                            usedPhys.toFloat() / resources.physicalTotalBytes.toFloat()
                        } else 0f

                        ResourceMeterBar(
                            label = "Physical RAM Used (Excludes Virtual Swap)",
                            valueText = "${DeviceResourceMonitor.formatBytes(usedPhys)} / ${DeviceResourceMonitor.formatBytes(resources.physicalTotalBytes)}",
                            fraction = physFrac
                        )

                        val usedStorage = (resources.storageTotalBytes - resources.storageAvailableBytes).coerceAtLeast(0L)
                        val storFrac = if (resources.storageTotalBytes > 0L) {
                            usedStorage.toFloat() / resources.storageTotalBytes.toFloat()
                        } else 0f

                        ResourceMeterBar(
                            label = "App Storage Available",
                            valueText = "${DeviceResourceMonitor.formatBytes(resources.storageAvailableBytes)} free",
                            fraction = storFrac,
                            accentColor = VioletSecondary
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MetricTile(
                                label = "App RSS",
                                value = DeviceResourceMonitor.formatBytes(resources.appRssBytes),
                                modifier = Modifier.weight(1f)
                            )
                            MetricTile(
                                label = "CPU Load",
                                value = resources.cpuUsagePercent?.let { "$it%" } ?: "—",
                                modifier = Modifier.weight(1f)
                            )
                            MetricTile(
                                label = "Swap / zRAM",
                                value = DeviceResourceMonitor.formatBytes(resources.virtualSwapTotalBytes),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            label = "Gen Speed",
                            value = if (runtime.lastGenerationSpeedTps > 0.0) {
                                String.format("%.1f t/s", runtime.lastGenerationSpeedTps)
                            } else "—",
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "Prompt Eval",
                            value = if (runtime.lastPromptSpeedTps > 0.0) {
                                String.format("%.1f t/s", runtime.lastPromptSpeedTps)
                            } else "—",
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "Active Jobs",
                            value = "${runtime.activeInferenceRequests} inf / ${activeDlLabel(activeDownloads)}",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (runtime.lastError.isNotBlank() || server.lastError.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small
                        ) {
                            Text(
                                text = runtime.lastError.ifBlank { server.lastError },
                                style = MaterialTheme.typography.bodySmall,
                                color = CoralError,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }
        }

        // Studio Navigation Grid (All 7 modules quickly reachable)
        item {
            SectionTitle(title = "Studio Modules", subtitle = "Jump directly to any platform workspace")
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickModuleCard(
                        icon = Icons.Default.Storage,
                        title = "Models",
                        subtitle = "Import & HF",
                        onClick = onNavigateModels,
                        tag = "quick_nav_models",
                        modifier = Modifier.weight(1f)
                    )
                    QuickModuleCard(
                        icon = Icons.AutoMirrored.Filled.Chat,
                        title = "Chat Studio",
                        subtitle = "Local inference",
                        onClick = onNavigateChat,
                        tag = "quick_nav_chat",
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickModuleCard(
                        icon = Icons.Default.Extension,
                        title = "LoRA Adapters",
                        subtitle = "${runtime.activeLoraCount} active",
                        onClick = onNavigateLora,
                        tag = "quick_nav_lora",
                        modifier = Modifier.weight(1f)
                    )
                    QuickModuleCard(
                        icon = Icons.Default.ScatterPlot,
                        title = "Embeddings",
                        subtitle = runtime.activeEmbeddingModel?.let { "${runtime.embeddingDimensions}d" } ?: "On-demand",
                        onClick = onNavigateEmbeddings,
                        tag = "quick_nav_embeddings",
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickModuleCard(
                        icon = Icons.Default.Dns,
                        title = "API Server",
                        subtitle = if (server.isRunning) "Port ${server.port}" else "OpenAI v1",
                        onClick = onNavigateServer,
                        tag = "quick_nav_server",
                        modifier = Modifier.weight(1f)
                    )
                    QuickModuleCard(
                        icon = Icons.Default.Settings,
                        title = "Tuning",
                        subtitle = prefs.preset.label.substringBefore(" "),
                        onClick = onNavigateSettings,
                        tag = "quick_nav_settings",
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Native llama.cpp Backend Diagnostics Toggle
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showDiagnostics = !showDiagnostics },
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = "Native diagnostics",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Native Engine & KleidiAI Diagnostics",
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        Text(
                            text = if (showDiagnostics) "Hide" else "Show",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (showDiagnostics) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = runtime.systemDiagnostics.ifBlank { "Initializing llama.cpp..." },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

private fun activeDlLabel(count: Int): String = "${count} dl"

@Composable
private fun MetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.small
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun QuickModuleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .testTag(tag)
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
