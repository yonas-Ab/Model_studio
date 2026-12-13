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
}
