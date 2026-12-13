package com.example

import android.Manifest
import android.content.Context
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ApplicationProvider
import com.example.data.prefs.RuntimePreferences
import com.example.engine.DeviceResourceMonitor
import com.example.engine.DeviceResourceSnapshot
import com.example.engine.MemoryRiskLevel
import com.example.security.ApiKeyManager
import com.sae.llama.LlamaLoadMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaeCoreComponentsTest {

    @Test
    fun `main activity launches cleanly and handles 32-bit activity result request codes`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertNotNull(activity)

        // Flush Compose effects (including POST_NOTIFICATIONS runtime request on Android 13+)
        shadowOf(Looper.getMainLooper()).idle()

        // Explicitly exercise ActivityResultRegistry on MainActivity (FragmentActivity)
        // which generates >= 0x10000 request codes and previously crashed on fragment:1.2.5
        val permLauncher = activity.activityResultRegistry.register(
            "test_perm",
            ActivityResultContracts.RequestPermission()
        ) { }
        permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        permLauncher.unregister()

        val docLauncher = activity.activityResultRegistry.register(
            "test_doc",
            ActivityResultContracts.OpenDocument()
        ) { }
        docLauncher.launch(arrayOf("application/octet-stream", "*/*"))
        docLauncher.unregister()

        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `api key manager generates verifies regenerates and revokes 256-bit keys`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApiKeyManager(context)

        assertTrue(manager.status.value.hasKey)
        assertFalse(manager.status.value.isRevoked)

        val initialKey = manager.revealKeyAfterAuth()
        assertNotNull(initialKey)
        assertTrue(initialKey!!.startsWith("sae-sk-"))
        assertTrue(manager.verifyBearerHeader("Bearer $initialKey"))
        assertFalse(manager.verifyBearerHeader("Bearer invalid-token"))
        assertFalse(manager.verifyBearerHeader(null))

        val regenerated = manager.regenerateKey()
        assertNotEquals(initialKey, regenerated)
        assertFalse(manager.verifyBearerHeader("Bearer $initialKey"))
        assertTrue(manager.verifyBearerHeader("Bearer $regenerated"))

        manager.revokeKey()
        assertFalse(manager.status.value.hasKey)
        assertTrue(manager.status.value.isRevoked)
        assertNull(manager.revealKeyAfterAuth())
        assertFalse(manager.verifyBearerHeader("Bearer $regenerated"))
    }

    @Test
    fun `device resource monitor warns accurately without counting virtual swap as physical ram`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val monitor = DeviceResourceMonitor(context)

        // Simulate TECNO Pop 8: 4 GB physical RAM, 4 GB virtual swap, tight free physical RAM
        val tightSnap = DeviceResourceSnapshot(
            deviceModel = "TECNO BG6",
            socInfo = "Unisoc T606",
            cpuCores = 8,
            cpuUsagePercent = 24,
            physicalTotalBytes = 4L * 1024 * 1024 * 1024,
            physicalAvailableBytes = 1_100L * 1024 * 1024,
            lowMemoryThresholdBytes = 350L * 1024 * 1024,
            isLowMemory = false,
            virtualSwapTotalBytes = 4L * 1024 * 1024 * 1024, // virtual swap must NOT rescue physical headroom
            appRssBytes = 120L * 1024 * 1024,
            nativeHeapBytes = 40L * 1024 * 1024,
            storageAvailableBytes = 20L * 1024 * 1024 * 1024,
            storageTotalBytes = 64L * 1024 * 1024 * 1024
        )

        // Small 650MB model with 2048 ctx and mmap -> ~468 + 286 + 120 = ~874MB -> CAUTION (tight vs 750MB usable)
        val caution = monitor.assessModelLoadRisk(
            snap = tightSnap,
            modelSizeBytes = 650L * 1024 * 1024,
            contextSize = 2048,
            loadMode = LlamaLoadMode.MMAP
        )
        assertEquals(MemoryRiskLevel.CAUTION, caution.riskLevel)

        // 2.2 GB model with 2048 ctx -> exceeds 1.1 GB free physical RAM -> DANGER despite 4 GB virtual swap
        val danger = monitor.assessModelLoadRisk(
            snap = tightSnap,
            modelSizeBytes = 2_200L * 1024 * 1024,
            contextSize = 2048,
            loadMode = LlamaLoadMode.MMAP
        )
        assertEquals(MemoryRiskLevel.DANGER, danger.riskLevel)

        // Plenty of free physical RAM (2.6 GB) with tiny 400 MB model -> SAFE
        val healthySnap = tightSnap.copy(physicalAvailableBytes = 2_600L * 1024 * 1024)
        val safe = monitor.assessModelLoadRisk(
            snap = healthySnap,
            modelSizeBytes = 400L * 1024 * 1024,
            contextSize = 2048,
            loadMode = LlamaLoadMode.MMAP
        )
        assertEquals(MemoryRiskLevel.SAFE, safe.riskLevel)
    }

    @Test
    fun `runtime preferences default to conservative tecno pop 8 settings`() {
        val defaults = RuntimePreferences()
        assertEquals(2, defaults.threads)
        assertEquals(2048, defaults.contextSize)
        assertEquals(256, defaults.batchSize)
        assertEquals(LlamaLoadMode.MMAP, defaults.loadMode)
        assertEquals(1515, defaults.serverPort)
        assertFalse(defaults.lanAccessEnabled)
        assertTrue(defaults.apiAuthEnabled)
        assertTrue(defaults.lowMemGuardEnabled)
    }

    @Test
    fun `updating or touching conversation preserves all chat messages`() = kotlinx.coroutines.test.runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.db.SaeDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val repo = com.example.data.db.SaeRepository(db, context)
            val conv = com.example.data.db.ConversationEntity(
                id = "conv-1",
                title = "New Chat"
            )
            repo.upsertConversation(conv)

            val userMsg = com.example.data.db.MessageEntity(
                id = "msg-user-1",
                conversationId = conv.id,
                role = "user",
                content = "Hello local model"
            )
            repo.upsertMessage(userMsg)
            repo.renameConversation(conv.id, "Hello local model")

            val assistantMsg = com.example.data.db.MessageEntity(
                id = "msg-assistant-1",
                conversationId = conv.id,
                role = "assistant",
                content = "Hello! Running locally on your device.",
                generatedTokens = 7
            )
            repo.upsertMessage(assistantMsg)

            // Both operations previously wiped messages via INSERT OR REPLACE + ON DELETE CASCADE
            repo.touchConversation(conv.id)
            repo.upsertConversation(conv.copy(temperature = 0.5f, updatedAt = System.currentTimeMillis()))

            val persisted = repo.getMessagesOnce(conv.id)
            assertEquals(2, persisted.size)
            assertEquals("Hello local model", persisted[0].content)
            assertEquals("Hello! Running locally on your device.", persisted[1].content)
        } finally {
            db.close()
        }
    }

    @Test
    fun `model importer stores pointer without duplicating file into app storage`() = kotlinx.coroutines.test.runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.db.SaeDatabase::class.java
        ).allowMainThreadQueries().build()
        val tempDir = java.io.File(context.cacheDir, "pointer_test").apply { mkdirs() }
        val ggufFile = java.io.File(tempDir, "tiny-qwen-q4_k_m.gguf")
        try {
            // Minimal valid GGUF v3 header (magic + version=3 + tensorCount=0 + kvCount=0 + padding)
            val buf = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buf.putInt(0x46554747) // GGUF
            buf.putInt(3)          // version 3
            buf.putLong(0L)        // tensor count
            buf.putLong(0L)        // kv count
            ggufFile.writeBytes(buf.array())

            val repo = com.example.data.db.SaeRepository(db, context)
            val importer = com.example.engine.ModelImporter(context, repo)
            val modelsDirBefore = java.io.File(context.filesDir, "models").listFiles()?.size ?: 0

            val result = importer.importGgufFromUri(android.net.Uri.fromFile(ggufFile))
            assertTrue(result is com.example.engine.ImportResult.ModelImported)
            val imported = (result as com.example.engine.ImportResult.ModelImported).model
            assertEquals("SAF_POINTER", imported.sourceType)
            assertEquals(android.net.Uri.fromFile(ggufFile).toString(), imported.filePath)
            assertEquals(64L, imported.sizeBytes)

            val modelsDirAfter = java.io.File(context.filesDir, "models").listFiles()?.size ?: 0
            assertEquals(modelsDirBefore, modelsDirAfter)
            assertTrue(com.example.engine.ModelFileAccess.isContentUri("content://com.android.providers.downloads/document/42"))
        } finally {
            ggufFile.delete()
            tempDir.deleteRecursively()
            db.close()
        }
    }
}
