package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.prefs.PerformancePreset
import com.example.data.prefs.RuntimePreferences
import com.example.engine.DeviceResourceSnapshot
import com.example.engine.RuntimeStatus
import com.example.ui.components.SectionTitle
import com.example.ui.theme.CyanPrimary
import com.sae.llama.LlamaFlashAttnMode
import com.sae.llama.LlamaLoadMode
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    prefs: RuntimePreferences,
    resources: DeviceResourceSnapshot?,
    runtime: RuntimeStatus,
    onApplyPreset: (PerformancePreset) -> Unit,
    onUpdateEngineTuning: (Int, Int, Int, Int, LlamaLoadMode, LlamaFlashAttnMode) -> Unit,
    onUpdateGuards: (Boolean, Boolean, Boolean) -> Unit,
    onUpdateDefaultSystemPrompt: (String) -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onPostMessage: (String) -> Unit
) {
    val maxCores = (resources?.cpuCores ?: 8).coerceIn(2, 8)
    var threads by remember(prefs.threads) { mutableIntStateOf(prefs.threads) }
    var contextSize by remember(prefs.contextSize) { mutableIntStateOf(prefs.contextSize) }
    var batchSize by remember(prefs.batchSize) { mutableIntStateOf(prefs.batchSize) }
    var ubatchSize by remember(prefs.ubatchSize) { mutableIntStateOf(prefs.ubatchSize) }
    var loadMode by remember(prefs.loadMode) { mutableStateOf(prefs.loadMode) }
    var flashAttn by remember(prefs.flashAttn) { mutableStateOf(prefs.flashAttn) }
    var defaultSysPrompt by remember(prefs.defaultSystemPrompt) { mutableStateOf(prefs.defaultSystemPrompt) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            SectionTitle(
                title = "Engine & Device Tuning",
                subtitle = "Tuned for ARM64 low-RAM devices (TECNO Pop 8 / Unisoc T606 • 2×A75 + 6×A55)"
            )
        }

        // Performance Presets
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
                    Text("Performance Presets", style = MaterialTheme.typography.titleSmall)
                    PerformancePreset.entries.forEach { preset ->
                        val selected = prefs.preset == preset
                        Surface(
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(
                                1.dp,
                                if (selected) CyanPrimary else MaterialTheme.colorScheme.outlineVariant
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(preset.label, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = preset.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = { onApplyPreset(preset) },
                                    modifier = Modifier.testTag("preset_${preset.name.lowercase()}")
                                ) {
                                    Text(if (selected) "Active" else "Apply")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Advanced Engine Parameters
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
                    Text("Manual llama.cpp Parameters", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Applies on next model load. Keep 2 threads on Unisoc T606 to stay on Cortex-A75 big cores.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Text("CPU Inference Threads: $threads (device max $maxCores)", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = threads.toFloat(),
                        onValueChange = { threads = it.roundToInt().coerceIn(1, maxCores) },
                        valueRange = 1f..maxCores.toFloat()
                    )

                    Text("Context Window (n_ctx): $contextSize tokens", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(512, 1024, 2048, 4096, 8192).forEach { ctxOpt ->
                            FilterChip(
                                selected = contextSize == ctxOpt,
                                onClick = { contextSize = ctxOpt },
                                label = { Text("$ctxOpt", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Text("Batch Size (n_batch): $batchSize / uBatch: $ubatchSize", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(128, 256, 512).forEach { b ->
                            FilterChip(
                                selected = batchSize == b,
                                onClick = {
                                    batchSize = b
                                    ubatchSize = ubatchSize.coerceAtMost(b)
                                },
                                label = { Text("batch $b", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Text("Memory Load Mode", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LlamaLoadMode.entries.forEach { mode ->
                            FilterChip(
                                selected = loadMode == mode,
                                onClick = { loadMode = mode },
                                label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Text("Flash Attention", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LlamaFlashAttnMode.entries.forEach { fa ->
                            FilterChip(
                                selected = flashAttn == fa,
                                onClick = { flashAttn = fa },
                                label = { Text(fa.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Button(
                        onClick = {
                            onUpdateEngineTuning(threads, contextSize, batchSize, ubatchSize, loadMode, flashAttn)
                            onPostMessage("Saved engine parameters (applies on next model load)")
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("save_engine_tuning_button")
                    ) {
                        Text("Save Engine Settings")
                    }
                }
            }
        }

        // Resource & Lifecycle Guards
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
                    Text("Resource & Lifecycle Guards", style = MaterialTheme.typography.titleSmall)

                    GuardToggleRow(
                        title = "Low Physical RAM Warning",
                        subtitle = "Warn before loading models likely to trigger Android LMKD kill",
                        checked = prefs.lowMemGuardEnabled,
                        onCheckedChange = {
                            onUpdateGuards(it, prefs.autoUnloadEmbedding, prefs.foregroundServiceEnabled)
                        }
                    )

                    GuardToggleRow(
                        title = "Auto-Unload Embedding Model",
                        subtitle = "Release embedding model right after /v1/embeddings API calls",
                        checked = prefs.autoUnloadEmbedding,
                        onCheckedChange = {
                            onUpdateGuards(prefs.lowMemGuardEnabled, it, prefs.foregroundServiceEnabled)
                        }
                    )

                    GuardToggleRow(
                        title = "Background Foreground Service",
                        subtitle = "Keep Android 13 dataSync notification active for background server & downloads",
                        checked = prefs.foregroundServiceEnabled,
                        onCheckedChange = {
                            onUpdateGuards(prefs.lowMemGuardEnabled, prefs.autoUnloadEmbedding, it)
                        }
                    )
                }
            }
        }

        // Default System Prompt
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
                    Text("Default System Prompt", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = defaultSysPrompt,
                        onValueChange = { defaultSysPrompt = it },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onUpdateDefaultSystemPrompt(defaultSysPrompt)
                            onPostMessage("Saved default system prompt")
                        }
                    ) { Text("Update Default Prompt") }
                }
            }
        }

        // Native Build Info
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("llama.cpp Build & CPU Features", style = MaterialTheme.typography.titleSmall)
                        OutlinedButton(onClick = onRefreshDiagnostics) { Text("Refresh") }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = runtime.systemDiagnostics.ifBlank { "No diagnostic info available" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun GuardToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
