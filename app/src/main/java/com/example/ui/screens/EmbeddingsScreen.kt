package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScatterPlot
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.example.data.db.ModelEntity
import com.example.data.prefs.RuntimePreferences
import com.example.engine.DeviceResourceMonitor
import com.example.engine.ModelLoadPhase
import com.example.engine.RuntimeStatus
import com.example.ui.EmbeddingPlaygroundState
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.MonoTag
import com.example.ui.components.SectionTitle
import com.example.ui.components.StatusPill
import com.example.ui.components.phaseColor
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldOk
import com.example.ui.theme.VioletSecondary
import com.sae.llama.EmbeddingNormalizeMode
import com.sae.llama.LlamaPoolingType

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EmbeddingsScreen(
    embeddingModels: List<ModelEntity>,
    runtime: RuntimeStatus,
    prefs: RuntimePreferences,
    playground: EmbeddingPlaygroundState,
    onImportEmbeddingUri: (Uri) -> Unit,
    onLoadEmbeddingModel: (ModelEntity) -> Unit,
    onUnloadEmbeddingModel: () -> Unit,
    onUpdateOptions: (LlamaPoolingType, EmbeddingNormalizeMode) -> Unit,
    onUpdateTexts: (String, String) -> Unit,
    onRunEmbedding: (Boolean) -> Unit
) {
    var compareMode by remember { mutableStateOf(true) }
    val safEmbLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportEmbeddingUri(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            SectionTitle(
                title = "Embedding Studio",
                subtitle = "Isolated embedding slot • /v1/embeddings ready"
            )
            Button(
                onClick = { safEmbLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("import_embedding_button")
            ) {
                Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Import Embedding GGUF")
            }
        }

        // Active Embedding Runtime Status
        item {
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
                        Text("Embedding Runtime", style = MaterialTheme.typography.titleSmall)
                        StatusPill(
                            label = runtime.embeddingPhase.name,
                            color = phaseColor(runtime.embeddingPhase.name)
                        )
                    }
                    val active = runtime.activeEmbeddingModel
                    if (active != null) {
                        Text(
                            text = active.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            MonoTag("dim ${runtime.embeddingDimensions}", contentColor = VioletSecondary)
                            MonoTag(runtime.embeddingPooling.label)
                            MonoTag(prefs.embeddingNormalize.label)
                        }
                        OutlinedButton(
                            onClick = onUnloadEmbeddingModel,
                            modifier = Modifier.testTag("unload_embedding_button")
                        ) {
                            Text("Unload Embedding Model")
                        }
                    } else {
                        Text(
                            text = "No embedding model loaded. On-demand loading preserves your active chat model without replacing it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Pooling & Normalization Config
        item {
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
                    Text("Pooling Strategy", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LlamaPoolingType.entries.forEach { pool ->
                            FilterChip(
                                selected = prefs.embeddingPooling == pool,
                                onClick = { onUpdateOptions(pool, prefs.embeddingNormalize) },
                                label = { Text(pool.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Text("Vector Normalization", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        EmbeddingNormalizeMode.entries.forEach { norm ->
                            FilterChip(
                                selected = prefs.embeddingNormalize == norm,
                                onClick = { onUpdateOptions(prefs.embeddingPooling, norm) },
                                label = { Text(norm.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            }
        }

        // Embedding Playground
        item {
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
                        Text("Vector Playground", style = MaterialTheme.typography.titleSmall)
                        FilterChip(
                            selected = compareMode,
                            onClick = { compareMode = !compareMode },
                            label = { Text("Compare Cosine", style = MaterialTheme.typography.labelSmall) }
                        )
                    }

                    OutlinedTextField(
                        value = playground.textA,
                        onValueChange = { onUpdateTexts(it, playground.textB) },
                        label = { Text("Input Text A") },
                        maxLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("embedding_input_a")
                    )

                    if (compareMode) {
                        OutlinedTextField(
                            value = playground.textB,
                            onValueChange = { onUpdateTexts(playground.textA, it) },
                            label = { Text("Input Text B") },
                            maxLines = 3,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("embedding_input_b")
                        )
                    }

                    Button(
                        onClick = { onRunEmbedding(compareMode) },
                        enabled = !playground.isComputing && playground.textA.isNotBlank() && embeddingModels.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("compute_embedding_button")
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (playground.isComputing) "Computing..." else "Generate Embeddings")
                    }

                    if (playground.error.isNotBlank()) {
                        Text(
                            text = playground.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    if (playground.dims > 0) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            MonoTag("dims ${playground.dims}", contentColor = CyanPrimary)
                            MonoTag("${playground.tokensA} tok")
                            MonoTag("${playground.latencyMs} ms")
                            playground.cosineSimilarity?.let { sim ->
                                MonoTag("cos ${String.format("%.4f", sim)}", contentColor = EmeraldOk)
                            }
                        }
                        Text(
                            text = "Vector[0..11]: [${playground.previewA.joinToString(", ") { String.format("%.4f", it) }} ...]",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Imported Embedding Models
        item {
            SectionTitle(title = "Embedding Models (${embeddingModels.size})")
        }

        if (embeddingModels.isEmpty()) {
            item {
                EmptyStatePanel(
                    icon = Icons.Default.ScatterPlot,
                    title = "No embedding models imported",
                    description = "Import a GGUF embedding model (such as nomic-embed-text, bge-small, or all-MiniLM) to generate vectors locally and power POST /v1/embeddings.",
                    actionLabel = "Import Embedding GGUF",
                    actionTag = "empty_import_embedding_button",
                    onAction = { safEmbLauncher.launch(arrayOf("*/*")) }
                )
            }
        } else {
            items(embeddingModels, key = { it.id }) { model ->
                val isLoaded = runtime.activeEmbeddingModel?.id == model.id &&
                    runtime.embeddingPhase == ModelLoadPhase.LOADED
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(
                        1.dp,
                        if (isLoaded) EmeraldOk.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = model.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${model.architecture} • ${model.quantization} • ${DeviceResourceMonitor.formatBytes(model.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        if (isLoaded) {
                            OutlinedButton(onClick = onUnloadEmbeddingModel) { Text("Unload") }
                        } else {
                            Button(onClick = { onLoadEmbeddingModel(model) }) { Text("Load") }
                        }
                    }
                }
            }
        }
    }
}
