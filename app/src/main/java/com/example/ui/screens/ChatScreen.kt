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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.ConversationEntity
import com.example.data.db.MessageEntity
import com.example.data.db.ModelEntity
import com.example.engine.ModelLoadPhase
import com.example.engine.RuntimeStatus
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.MonoTag
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldOk
import com.example.ui.theme.VioletSecondary

@Composable
fun ChatScreen(
    conversations: List<ConversationEntity>,
    activeConversationId: String?,
    messages: List<MessageEntity>,
    streamingText: String,
    runtime: RuntimeStatus,
    chatModels: List<ModelEntity>,
    onSelectConversation: (String) -> Unit,
    onCreateConversation: () -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onSendMessage: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onRegenerateLast: (String) -> Unit,
    onEditAndResend: (MessageEntity, String) -> Unit,
    onUpdateSampling: (ConversationEntity, String, Float, Float, Int, Float, Float, Int, String) -> Unit,
    onLoadModel: (ModelEntity) -> Unit,
    onNavigateModels: () -> Unit
) {
    val activeConv = conversations.firstOrNull { it.id == activeConversationId }
    var promptInput by remember { mutableStateOf("") }
    var showConversationsDialog by remember { mutableStateOf(false) }
    var showSamplingDialog by remember { mutableStateOf(false) }
    var showModelPickerDialog by remember { mutableStateOf(false) }
    var editingMessage by remember { mutableStateOf<MessageEntity?>(null) }

    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, streamingText) {
        val target = messages.size + if (streamingText.isNotEmpty()) 1 else 0
        if (target > 0) {
            listState.animateScrollToItem(target - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        // Compact Top Studio Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { showModelPickerDialog = true },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeConv?.title ?: "Chat Studio",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val modelLabel = runtime.activeChatModel?.let {
                            val lora = if (runtime.activeLoraCount > 0) " + ${runtime.activeLoraCount} LoRA" else ""
                            "${it.name} (${it.quantization})$lora"
                        } ?: "Tap to select & load GGUF model"
                        Text(
                            text = modelLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (runtime.chatModelPhase == ModelLoadPhase.LOADED) EmeraldOk else MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row {
                    IconButton(
                        onClick = { showConversationsDialog = true },
                        modifier = Modifier.testTag("chat_history_button")
                    ) {
                        Icon(Icons.Default.History, contentDescription = "Conversations")
                    }
                    IconButton(
                        onClick = onCreateConversation,
                        modifier = Modifier.testTag("chat_new_button")
                    ) {
                        Icon(Icons.Default.AddComment, contentDescription = "New Conversation")
                    }
                    IconButton(
                        onClick = { if (activeConv != null) showSamplingDialog = true },
                        modifier = Modifier.testTag("chat_sampling_button")
                    ) {
                        Icon(Icons.Default.Tune, contentDescription = "Sampling & Prompt Settings")
                    }
                }
            }
        }

        // Message Feed
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (messages.isEmpty() && streamingText.isEmpty()) {
                item {
                    EmptyStatePanel(
                        icon = Icons.Outlined.Forum,
                        title = if (runtime.activeChatModel != null) "Ready for Local Inference" else "No Model Loaded",
                        description = if (runtime.activeChatModel != null) {
                            "Model ${runtime.activeChatModel.name} is loaded in llama.cpp (${runtime.actualContextSize} ctx). Type a message below."
                        } else {
                            "Load a GGUF model from your library to chat privately on-device."
                        },
                        actionLabel = if (runtime.activeChatModel == null) "Select Model" else null,
                        actionTag = "chat_empty_select_model_button",
                        onAction = if (runtime.activeChatModel == null) {
                            { if (chatModels.isNotEmpty()) showModelPickerDialog = true else onNavigateModels() }
                        } else null
                    )
                }
            }

            items(messages, key = { it.id }) { msg ->
                val isUser = msg.role == "user"
                val isLastAssistant = !isUser && msg.id == messages.lastOrNull { it.role == "assistant" }?.id
                ChatBubble(
                    message = msg,
                    isUser = isUser,
                    isLastAssistant = isLastAssistant && !runtime.isGenerating,
                    onEdit = { editingMessage = msg },
                    onRegenerate = { activeConversationId?.let(onRegenerateLast) }
                )
            }

            if (runtime.isGenerating) {
                item(key = "streaming_bubble") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(0.94f),
                        color = MaterialTheme.colorScheme.surface,
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, CyanPrimary.copy(alpha = 0.45f))
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "Generating (${runtime.activeChatModel?.name ?: "llama.cpp"})...",
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanPrimary
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = streamingText.ifEmpty { "..." },
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }

        // Composer Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = promptInput,
                    onValueChange = { promptInput = it },
                    placeholder = { Text("Message local model...", style = MaterialTheme.typography.bodyMedium) },
                    maxLines = 4,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_prompt_input")
                )

                if (runtime.isGenerating) {
                    Button(
                        onClick = onStopGeneration,
                        colors = ButtonDefaults.buttonColors(containerColor = CoralError),
                        modifier = Modifier
                            .height(52.dp)
                            .testTag("chat_stop_button")
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop Generation")
                    }
                } else {
                    Button(
                        onClick = {
                            if (promptInput.isNotBlank()) {
                                val text = promptInput
                                promptInput = ""
                                onSendMessage(text)
                            }
                        },
                        enabled = promptInput.isNotBlank() && runtime.chatModelPhase == ModelLoadPhase.LOADED,
                        modifier = Modifier
                            .height(52.dp)
                            .testTag("chat_send_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                    }
                }
            }
        }
    }

    if (showConversationsDialog) {
        ConversationsSheetDialog(
            conversations = conversations,
            activeId = activeConversationId,
            onSelect = {
                onSelectConversation(it)
                showConversationsDialog = false
            },
            onCreate = {
                onCreateConversation()
                showConversationsDialog = false
            },
            onRename = onRenameConversation,
            onDelete = onDeleteConversation,
            onDismiss = { showConversationsDialog = false }
        )
    }

    if (showModelPickerDialog) {
        AlertDialog(
            onDismissRequest = { showModelPickerDialog = false },
            title = { Text("Select Chat Model") },
            text = {
                if (chatModels.isEmpty()) {
                    Text("No chat GGUF models imported yet.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        chatModels.forEach { m ->
                            val loaded = runtime.activeChatModel?.id == m.id
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onLoadModel(m)
                                        showModelPickerDialog = false
                                    },
                                color = if (loaded) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                                shape = MaterialTheme.shapes.small
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(m.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${m.architecture} • ${m.quantization}", style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (loaded) MonoTag("ACTIVE", contentColor = EmeraldOk)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModelPickerDialog = false }) { Text("Close") }
            }
        )
    }

    if (showSamplingDialog && activeConv != null) {
        SamplingSettingsDialog(
            conversation = activeConv,
            onSave = { sys, temp, topP, topK, minP, rep, maxTok, tmpl ->
                onUpdateSampling(activeConv, sys, temp, topP, topK, minP, rep, maxTok, tmpl)
                showSamplingDialog = false
            },
            onDismiss = { showSamplingDialog = false }
        )
    }

    editingMessage?.let { msg ->
        var editedText by remember(msg.id) { mutableStateOf(msg.content) }
        AlertDialog(
            onDismissRequest = { editingMessage = null },
            title = { Text("Edit & Resend Message") },
            text = {
                OutlinedTextField(
                    value = editedText,
                    onValueChange = { editedText = it },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 6
                )
            },
            confirmButton = {
                Button(onClick = {
                    onEditAndResend(msg, editedText)
                    editingMessage = null
                }) { Text("Resend") }
            },
            dismissButton = {
                OutlinedButton(onClick = { editingMessage = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ChatBubble(
    message: MessageEntity,
    isUser: Boolean,
    isLastAssistant: Boolean,
    onEdit: () -> Unit,
    onRegenerate: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.92f),
            color = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(
                1.dp,
                if (isUser) CyanPrimary.copy(alpha = 0.35f) else MaterialTheme.colorScheme.outlineVariant
            )
        ) {
            Column(modifier = Modifier.padding(11.dp)) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (!isUser && (message.generatedTokens > 0 || message.modelNameUsed.isNotBlank())) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (message.generatedTokens > 0) {
                            MonoTag("${message.generatedTokens} tok")
                            MonoTag(String.format("%.1f t/s", message.generationSpeedTps), contentColor = CyanPrimary)
                        }
                        if (message.promptTokens > 0) {
                            MonoTag(String.format("pp %.1f t/s", message.promptSpeedTps))
                        }
                        if (message.adapterSummary.isNotBlank() && message.adapterSummary != "None") {
                            MonoTag("LoRA", contentColor = VioletSecondary)
                        }
                    }
                }

                if (isUser || isLastAssistant) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        if (isUser) {
                            TextButton(onClick = onEdit, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Edit", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (isLastAssistant) {
                            TextButton(onClick = onRegenerate, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Regenerate", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationsSheetDialog(
    conversations: List<ConversationEntity>,
    activeId: String?,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var renamingConv by remember { mutableStateOf<ConversationEntity?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Conversations") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(onClick = onCreate, modifier = Modifier.fillMaxWidth()) {
                    Text("New Conversation")
                }
                conversations.forEach { conv ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(conv.id) },
                        color = if (conv.id == activeId) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = conv.title,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            IconButton(onClick = { renamingConv = conv }) {
                                Icon(Icons.Default.Edit, contentDescription = "Rename", modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { onDelete(conv.id) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )

    renamingConv?.let { c ->
        var title by remember(c.id) { mutableStateOf(c.title) }
        AlertDialog(
            onDismissRequest = { renamingConv = null },
            title = { Text("Rename Conversation") },
            text = {
                OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true)
            },
            confirmButton = {
                Button(onClick = {
                    onRename(c.id, title)
                    renamingConv = null
                }) { Text("Save") }
            },
            dismissButton = {
                OutlinedButton(onClick = { renamingConv = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SamplingSettingsDialog(
    conversation: ConversationEntity,
    onSave: (String, Float, Float, Int, Float, Float, Int, String) -> Unit,
    onDismiss: () -> Unit
) {
    var systemPrompt by remember { mutableStateOf(conversation.systemPrompt) }
    var temp by remember { mutableFloatStateOf(conversation.temperature) }
    var topP by remember { mutableFloatStateOf(conversation.topP) }
    var topK by remember { mutableIntStateOf(conversation.topK) }
    var minP by remember { mutableFloatStateOf(conversation.minP) }
    var repeatPenalty by remember { mutableFloatStateOf(conversation.repeatPenalty) }
    var maxTokens by remember { mutableIntStateOf(conversation.maxTokens) }
    var templateMode by remember { mutableStateOf(conversation.templateMode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chat Sampling & Template") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = systemPrompt,
                    onValueChange = { systemPrompt = it },
                    label = { Text("System Prompt") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Chat Template", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("auto", "chatml", "llama3", "gemma", "raw").forEach { mode ->
                        FilterChip(
                            selected = templateMode == mode,
                            onClick = { templateMode = mode },
                            label = { Text(mode, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                Text("Temperature: ${String.format("%.2f", temp)}", style = MaterialTheme.typography.labelMedium)
                Slider(value = temp, onValueChange = { temp = it }, valueRange = 0f..1.5f)

                Text("Top-P: ${String.format("%.2f", topP)}", style = MaterialTheme.typography.labelMedium)
                Slider(value = topP, onValueChange = { topP = it }, valueRange = 0.1f..1.0f)

                Text("Top-K: $topK", style = MaterialTheme.typography.labelMedium)
                Slider(value = topK.toFloat(), onValueChange = { topK = it.toInt() }, valueRange = 1f..100f)

                Text("Repeat Penalty: ${String.format("%.2f", repeatPenalty)}", style = MaterialTheme.typography.labelMedium)
                Slider(value = repeatPenalty, onValueChange = { repeatPenalty = it }, valueRange = 1.0f..1.5f)

                Text("Max Predict Tokens: $maxTokens", style = MaterialTheme.typography.labelMedium)
                Slider(value = maxTokens.toFloat(), onValueChange = { maxTokens = it.toInt() }, valueRange = 64f..2048f)
            }
        },
        confirmButton = {
            Button(onClick = { onSave(systemPrompt, temp, topP, topK, minP, repeatPenalty, maxTokens, templateMode) }) {
                Text("Apply")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
