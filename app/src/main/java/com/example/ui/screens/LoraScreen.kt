package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.LoraAdapterEntity
import com.example.data.db.ModelConfigPresetEntity
import com.example.data.db.ModelEntity
import com.example.engine.DeviceResourceMonitor
import com.example.engine.RuntimeStatus
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.MonoTag
import com.example.ui.components.SectionTitle
import com.example.ui.components.StatusPill
import com.example.ui.theme.AmberTertiary
import com.example.ui.theme.EmeraldOk
import com.example.ui.theme.VioletSecondary

@Composable
fun LoraScreen(
    loras: List<LoraAdapterEntity>,
    chatModels: List<ModelEntity>,
    presets: List<ModelConfigPresetEntity>,
    runtime: RuntimeStatus,
    onImportLoraUri: (Uri) -> Unit,
    onToggleEnabled: (LoraAdapterEntity, Boolean) -> Unit,
    onScaleChange: (LoraAdapterEntity, Float) -> Unit,
    onAssociateModel: (String, String?) -> Unit,
    onApplyToActiveModel: () -> Unit,
    onDeleteLora: (LoraAdapterEntity) -> Unit,
    onSavePreset: (String) -> Unit,
    onApplyPreset: (ModelConfigPresetEntity) -> Unit,
    onDeletePreset: (String) -> Unit
) {
    var showSavePresetDialog by remember { mutableStateOf(false) }

    val safLoraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportLoraUri(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            SectionTitle(
                title = "LoRA Adapter Manager",
                subtitle = "GGUF LoRA adapters via llama_adapter_lora_init & llama_set_adapters_lora"
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { safLoraLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("import_lora_button")
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import LoRA GGUF")
                }
                OutlinedButton(
                    onClick = onApplyToActiveModel,
                    enabled = runtime.activeChatModel != null,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("apply_lora_button")
                ) {
                    Text("Apply (${loras.count { it.enabled }})")
                }
            }
        }

        // Runtime Verification Banner
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Native Runtime Verification", style = MaterialTheme.typography.titleSmall)
                        StatusPill(
                            label = if (runtime.activeLoraCount > 0) "${runtime.activeLoraCount} ACTIVE" else "NONE ACTIVE",
                            color = if (runtime.activeLoraCount > 0) EmeraldOk else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = runtime.activeChatModel?.let {
                            "Base: ${it.name} (${it.architecture}) • Active adapters: ${runtime.activeLoraSummary}"
                        } ?: "No base model loaded. Only GGUF-converted LoRA adapters matching the base model architecture can be activated.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (runtime.loraCompatibilityWarning.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.WarningAmber,
                                contentDescription = "Compatibility Warning",
                                tint = AmberTertiary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = runtime.loraCompatibilityWarning,
                                style = MaterialTheme.typography.bodySmall,
                                color = AmberTertiary
                            )
                        }
                    }
                }
            }
        }

        if (loras.isEmpty()) {
            item {
                EmptyStatePanel(
                    icon = Icons.Default.Extension,
                    title = "No LoRA adapters imported",
                    description = "Import GGUF-formatted LoRA adapter files (converted via llama.cpp convert_lora_to_gguf.py). Multi-adapter stacking is supported when all enabled adapters match the loaded base model.",
                    actionLabel = "Import LoRA GGUF",
                    actionTag = "empty_import_lora_button",
                    onAction = { safLoraLauncher.launch(arrayOf("*/*")) }
                )
            }
        } else {
            items(loras, key = { it.id }) { adapter ->
                LoraAdapterCard(
                    adapter = adapter,
                    chatModels = chatModels,
                    activeBaseModel = runtime.activeChatModel,
                    onToggle = { onToggleEnabled(adapter, it) },
                    onScaleChange = { onScaleChange(adapter, it) },
                    onAssociateModel = { onAssociateModel(adapter.id, it) },
                    onDelete = { onDeleteLora(adapter) }
                )
            }
        }

        // Saved Model + LoRA Presets
        item {
            Spacer(Modifier.height(4.dp))
            SectionTitle(
                title = "Saved Model + LoRA Presets",
                subtitle = "Reusable base model, adapter scale, and context configurations",
                trailing = {
                    OutlinedButton(
                        onClick = { showSavePresetDialog = true },
                        enabled = runtime.activeChatModel != null,
                        modifier = Modifier.testTag("save_lora_preset_button")
                    ) {
                        Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save")
                    }
                }
            )
        }

        items(presets, key = { it.id }) { preset ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(preset.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "ctx ${preset.contextSize} • ${preset.threads}t • temp ${String.format("%.2f", preset.temperature)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row {
                        Button(onClick = { onApplyPreset(preset) }) { Text("Load") }
                        IconButton(onClick = { onDeletePreset(preset.id) }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Delete preset")
                        }
                    }
                }
            }
        }
    }

    if (showSavePresetDialog) {
        var presetName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text("Save Configuration Preset") },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("Preset Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    onSavePreset(presetName)
                    showSavePresetDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showSavePresetDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun LoraAdapterCard(
    adapter: LoraAdapterEntity,
    chatModels: List<ModelEntity>,
    activeBaseModel: ModelEntity?,
    onToggle: (Boolean) -> Unit,
    onScaleChange: (Float) -> Unit,
    onAssociateModel: (String?) -> Unit,
    onDelete: () -> Unit
) {
    var modelMenuExpanded by remember { mutableStateOf(false) }
    val associatedModel = chatModels.firstOrNull { it.id == adapter.associatedBaseModelId }
    val archMismatch = activeBaseModel != null &&
        adapter.architecture != "unknown" &&
        activeBaseModel.architecture != "unknown" &&
        !adapter.architecture.equals(activeBaseModel.architecture, ignoreCase = true)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            1.dp,
            if (adapter.enabled) VioletSecondary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = adapter.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MonoTag(adapter.architecture)
                        MonoTag(adapter.adapterType)
                        MonoTag(DeviceResourceMonitor.formatBytes(adapter.sizeBytes))
                        if (adapter.filePath.startsWith("content://", ignoreCase = true)) {
                            MonoTag("LINKED")
                        }
                    }
                }
                Switch(
                    checked = adapter.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag("toggle_lora_${adapter.id}")
                )
            }

            if (archMismatch) {
                Text(
                    text = "Warning: Adapter arch (${adapter.architecture}) differs from loaded model (${activeBaseModel?.architecture}).",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmberTertiary
                )
            } else if (!adapter.isCompatibleFormat) {
                Text(
                    text = adapter.compatibilityNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = AmberTertiary
                )
            }

            Column {
                Text(
                    text = "Adapter Scale: ${String.format("%.2f", adapter.scale)}",
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = adapter.scale,
                    onValueChange = onScaleChange,
                    valueRange = 0.0f..2.0f
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    OutlinedButton(onClick = { modelMenuExpanded = true }) {
                        Text(
                            text = associatedModel?.name?.let { "Base: $it" } ?: "Base: Any Compatible",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    DropdownMenu(
                        expanded = modelMenuExpanded,
                        onDismissRequest = { modelMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Any Compatible Model") },
                            onClick = {
                                onAssociateModel(null)
                                modelMenuExpanded = false
                            }
                        )
                        chatModels.forEach { m ->
                            DropdownMenuItem(
                                text = { Text("${m.name} (${m.architecture})") },
                                onClick = {
                                    onAssociateModel(m.id)
                                    modelMenuExpanded = false
                                }
                            )
                        }
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = "Delete LoRA",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
