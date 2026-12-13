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
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ModelTraining
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.data.db.DownloadRecordEntity
import com.example.data.db.ModelEntity
import com.example.engine.DeviceResourceMonitor
import com.example.engine.DeviceResourceSnapshot
import com.example.engine.HuggingFaceFileItem
import com.example.engine.ModelLoadPhase
import com.example.engine.RuntimeStatus
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.MonoTag
import com.example.ui.components.SectionTitle
import com.example.ui.components.StatusPill
import com.example.ui.components.phaseColor
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldOk
import com.example.ui.theme.VioletSecondary

private enum class ModelFilterTab(val label: String) {
    CHAT("Chat Models"),
    EMBEDDINGS("Embeddings"),
    DOWNLOADS("Downloads")
}

private val MODEL_CATEGORIES = listOf("General", "Chat", "Code", "Reasoning", "Embedding", "Uncategorized")

@Composable
fun ModelsScreen(
    allModels: List<ModelEntity>,
    downloads: List<DownloadRecordEntity>,
    runtime: RuntimeStatus,
    resources: DeviceResourceSnapshot?,
    importProgress: Float?,
    hfFiles: List<HuggingFaceFileItem>,
    hfLoading: Boolean,
    onImportUri: (Uri) -> Unit,
    onLoadChatModel: (ModelEntity) -> Unit,
    onUnloadChatModel: () -> Unit,
    onLoadEmbeddingModel: (ModelEntity) -> Unit,
    onUnloadEmbeddingModel: () -> Unit,
    onUpdateModelMeta: (String, String, String, Boolean) -> Unit,
    onDeleteModel: (ModelEntity) -> Unit,
    onInspectHfUrl: (String) -> Unit,
    onStartDownload: (String, String?, String, Boolean) -> Unit,
    onPauseDownload: (String) -> Unit,
    onResumeDownload: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRemoveDownloadRecord: (String) -> Unit
) {
    var selectedTab by remember { mutableStateOf(ModelFilterTab.CHAT) }
    var selectedCategory by remember { mutableStateOf("All") }
    var showDownloadDialog by remember { mutableStateOf(false) }
    var editingModel by remember { mutableStateOf<ModelEntity?>(null) }
    var deletingModel by remember { mutableStateOf<ModelEntity?>(null) }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportUri(uri)
    }

    val filteredModels = remember(allModels, selectedTab, selectedCategory) {
        val base = when (selectedTab) {
            ModelFilterTab.CHAT -> allModels.filter { !it.isEmbedding }
            ModelFilterTab.EMBEDDINGS -> allModels.filter { it.isEmbedding }
            ModelFilterTab.DOWNLOADS -> emptyList()
        }
        if (selectedCategory == "All") base else base.filter { it.category.equals(selectedCategory, true) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            SectionTitle(
                title = "Model Library",
                subtitle = resources?.let { "Free storage: ${DeviceResourceMonitor.formatBytes(it.storageAvailableBytes)}" }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { safLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("import_gguf_button")
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import GGUF")
                }
                OutlinedButton(
                    onClick = { showDownloadDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("open_download_dialog_button")
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("HF / URL")
                }
            }
        }

        if (importProgress != null) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Copying & validating GGUF header... ${(importProgress * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { importProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // Primary Tabs (Chat vs Embeddings vs Downloads)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ModelFilterTab.entries.forEach { tab ->
                    val count = when (tab) {
                        ModelFilterTab.CHAT -> allModels.count { !it.isEmbedding }
                        ModelFilterTab.EMBEDDINGS -> allModels.count { it.isEmbedding }
                        ModelFilterTab.DOWNLOADS -> downloads.size
                    }
                    FilterChip(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        label = { Text("${tab.label} ($count)", maxLines = 1) },
                        modifier = Modifier.testTag("model_tab_${tab.name.lowercase()}")
                    )
                }
            }
        }

        if (selectedTab != ModelFilterTab.DOWNLOADS) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("All", "General", "Chat", "Code", "Reasoning").forEach { cat ->
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text(cat, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }

            if (filteredModels.isEmpty()) {
                item {
                    EmptyStatePanel(
                        icon = Icons.Outlined.ModelTraining,
                        title = if (selectedTab == ModelFilterTab.EMBEDDINGS) "No embedding models yet" else "No chat models imported",
                        description = "Import a .gguf file from device storage via Android SAF or download publicly accessible GGUF models from Hugging Face.",
                        actionLabel = "Import GGUF File",
                        actionTag = "empty_import_gguf_button",
                        onAction = { safLauncher.launch(arrayOf("*/*")) }
                    )
                }
            } else {
                items(filteredModels, key = { it.id }) { model ->
                    val isActiveChat = runtime.activeChatModel?.id == model.id &&
                        runtime.chatModelPhase == ModelLoadPhase.LOADED
                    val isActiveEmb = runtime.activeEmbeddingModel?.id == model.id &&
                        runtime.embeddingPhase == ModelLoadPhase.LOADED
                    val isLoading = (runtime.activeChatModel?.id == model.id && runtime.chatModelPhase == ModelLoadPhase.LOADING) ||
                        (runtime.activeEmbeddingModel?.id == model.id && runtime.embeddingPhase == ModelLoadPhase.LOADING)

                    ModelLibraryCard(
                        model = model,
                        isLoaded = isActiveChat || isActiveEmb,
                        isLoading = isLoading,
                        onLoad = {
                            if (model.isEmbedding) onLoadEmbeddingModel(model) else onLoadChatModel(model)
                        },
                        onUnload = {
                            if (model.isEmbedding) onUnloadEmbeddingModel() else onUnloadChatModel()
                        },
                        onEdit = { editingModel = model },
                        onDelete = { deletingModel = model }
                    )
                }
            }
        } else {
            if (downloads.isEmpty()) {
                item {
                    EmptyStatePanel(
                        icon = Icons.Default.CloudDownload,
                        title = "No download history",
                        description = "Paste a Hugging Face repository (e.g. Qwen/Qwen2.5-0.5B-Instruct-GGUF) or direct .gguf URL to download with pause/resume.",
                        actionLabel = "Download from HF / URL",
                        actionTag = "empty_download_button",
                        onAction = { showDownloadDialog = true }
                    )
                }
            } else {
                items(downloads, key = { it.id }) { dl ->
                    DownloadRecordCard(
                        record = dl,
                        onPause = { onPauseDownload(dl.id) },
                        onResume = { onResumeDownload(dl.id) },
                        onCancel = { onCancelDownload(dl.id) },
                        onRemove = { onRemoveDownloadRecord(dl.id) }
                    )
                }
            }
        }
    }

    if (showDownloadDialog) {
        DownloadModelDialog(
            hfFiles = hfFiles,
            hfLoading = hfLoading,
            onInspect = onInspectHfUrl,
            onDownload = { url, title, cat, isEmb ->
                onStartDownload(url, title, cat, isEmb)
                selectedTab = ModelFilterTab.DOWNLOADS
                showDownloadDialog = false
            },
            onDismiss = { showDownloadDialog = false }
        )
    }

    editingModel?.let { model ->
        EditModelMetadataDialog(
            model = model,
            onSave = { name, cat, isEmb ->
                onUpdateModelMeta(model.id, name, cat, isEmb)
                editingModel = null
            },
            onDismiss = { editingModel = null }
        )
    }

    deletingModel?.let { model ->
        val isPointer = model.sourceType == "SAF_POINTER" || model.filePath.startsWith("content://", ignoreCase = true)
        AlertDialog(
            onDismissRequest = { deletingModel = null },
            title = { Text(if (isPointer) "Remove Model Pointer" else "Delete Model") },
            text = {
                Text(
                    if (isPointer) {
                        "Remove '${model.name}' pointer from Sae Model Studio? Your original GGUF file on device storage will not be deleted."
                    } else {
                        "Delete '${model.name}' (${DeviceResourceMonitor.formatBytes(model.sizeBytes)}) from app storage? This cannot be undone."
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteModel(model)
                        deletingModel = null
                    },
                    modifier = Modifier.testTag("confirm_delete_model_button")
                ) { Text(if (isPointer) "Remove" else "Delete") }
            },
            dismissButton = {
                OutlinedButton(onClick = { deletingModel = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ModelLibraryCard(
    model: ModelEntity,
    isLoaded: Boolean,
    isLoading: Boolean,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("model_card_${model.id}"),
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            1.dp,
            if (isLoaded) EmeraldOk.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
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
                Text(
                    text = model.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                StatusPill(
                    label = when {
                        isLoaded -> "LOADED"
                        isLoading -> "LOADING"
                        model.status == "MISSING_FILE" -> "MISSING"
                        else -> "UNLOADED"
                    },
                    color = when {
                        isLoaded -> EmeraldOk
                        isLoading -> CyanPrimary
                        model.status == "MISSING_FILE" -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MonoTag(model.architecture)
                MonoTag(model.quantization)
                MonoTag(DeviceResourceMonitor.formatBytes(model.sizeBytes))
                if (model.contextLength > 0) MonoTag("train ${model.contextLength}")
                if (model.sourceType == "SAF_POINTER" || model.filePath.startsWith("content://", ignoreCase = true)) {
                    MonoTag("LINKED", contentColor = CyanPrimary)
                }
                if (model.isEmbedding) MonoTag("EMBEDDING", contentColor = VioletSecondary)
            }

            Text(
                text = buildString {
                    append(model.category)
                    if (model.embeddingLength > 0) append(" • dim ${model.embeddingLength}")
                    if (model.chatTemplatePresent) append(" • chat template")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isLoaded) {
                    OutlinedButton(
                        onClick = onUnload,
                        modifier = Modifier.testTag("unload_model_${model.id}")
                    ) {
                        Text("Unload")
                    }
                } else {
                    Button(
                        onClick = onLoad,
                        enabled = !isLoading && model.status == "READY",
                        modifier = Modifier.testTag("load_model_${model.id}")
                    ) {
                        Text(if (isLoading) "Loading..." else "Load Model")
                    }
                }

                Row {
                    IconButton(onClick = onEdit, modifier = Modifier.testTag("edit_model_${model.id}")) {
                        Icon(Icons.Default.Edit, contentDescription = "Rename or categorize model")
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.testTag("delete_model_${model.id}")) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "Delete model",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadRecordCard(
    record: DownloadRecordEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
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
                Text(
                    text = record.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                StatusPill(label = record.status, color = phaseColor(record.status))
            }

            if (record.totalBytes > 0L) {
                val frac = (record.bytesDownloaded.toFloat() / record.totalBytes.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = "${DeviceResourceMonitor.formatBytes(record.bytesDownloaded)} / ${DeviceResourceMonitor.formatBytes(record.totalBytes)} (${(frac * 100).toInt()}%)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = "${DeviceResourceMonitor.formatBytes(record.bytesDownloaded)} downloaded",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (record.errorMessage.isNotBlank()) {
                Text(
                    text = record.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (record.status == "DOWNLOADING" || record.status == "QUEUED") {
                    OutlinedButton(onClick = onPause) {
                        Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Pause")
                    }
                    OutlinedButton(onClick = onCancel) {
                        Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cancel")
                    }
                } else if (record.status == "PAUSED" || record.status == "FAILED") {
                    Button(onClick = onResume) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Resume")
                    }
                    OutlinedButton(onClick = onCancel) { Text("Cancel") }
                } else {
                    TextButton(onClick = onRemove) { Text("Remove Record") }
                }
            }
        }
    }
}

@Composable
private fun DownloadModelDialog(
    hfFiles: List<HuggingFaceFileItem>,
    hfLoading: Boolean,
    onInspect: (String) -> Unit,
    onDownload: (String, String?, String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var urlInput by remember { mutableStateOf("Qwen/Qwen2.5-0.5B-Instruct-GGUF") }
    var isEmbedding by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download GGUF Model") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Enter a public Hugging Face repo (owner/repo or URL) or a direct .gguf file URL.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("HF Repo or Direct URL") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("download_url_input")
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Checkbox(checked = isEmbedding, onCheckedChange = { isEmbedding = it })
                    Text("Mark as Embedding model", style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onInspect(urlInput) },
                        enabled = !hfLoading && urlInput.isNotBlank(),
                        modifier = Modifier.testTag("inspect_hf_button")
                    ) {
                        Text(if (hfLoading) "Checking..." else "List HF Files")
                    }
                    if (urlInput.contains(".gguf", ignoreCase = true) || urlInput.startsWith("http")) {
                        Button(
                            onClick = {
                                onDownload(urlInput, null, if (isEmbedding) "Embedding" else "General", isEmbedding)
                            },
                            modifier = Modifier.testTag("download_direct_url_button")
                        ) {
                            Text("Direct Download")
                        }
                    }
                }
                if (hfFiles.isNotEmpty()) {
                    Text("Available GGUF files:", style = MaterialTheme.typography.labelMedium)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        hfFiles.take(6).forEach { file ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = MaterialTheme.shapes.small
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = file.path.substringAfterLast("/"),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (file.sizeBytes > 0) DeviceResourceMonitor.formatBytes(file.sizeBytes) else "Unknown size",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            onDownload(
                                                file.downloadUrl,
                                                file.path.substringAfterLast("/").removeSuffix(".gguf"),
                                                if (isEmbedding) "Embedding" else "Chat",
                                                isEmbedding
                                            )
                                        }
                                    ) { Text("Get") }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun EditModelMetadataDialog(
    model: ModelEntity,
    onSave: (String, String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(model.name) }
    var category by remember { mutableStateOf(model.category) }
    var isEmbedding by remember { mutableStateOf(model.isEmbedding) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Model Info") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Category", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    MODEL_CATEGORIES.take(4).forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isEmbedding, onCheckedChange = { isEmbedding = it })
                    Text("Embedding model", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(name, category, isEmbedding) }) { Text("Save") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
