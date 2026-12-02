package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Hf4AllRobolectricTest {

    @Test
    fun `app name matches HF4All`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("HF4All", context.getString(R.string.app_name))
    }

    @Test
    fun `embedded remote bootstrap resource preserves required safeguards and branches`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val script = context.resources.openRawResource(R.raw.remote_bootstrap)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

        // Model cap, cache mounts, Xet fallback, network shim, native & docker branches, ready markers
        assertTrue(script.contains("MAX_MODEL_BYTES=80000000000"))
        assertTrue(script.contains("/opt/hf4all-cache/huggingface:/hf-cache"))
        assertTrue(script.contains("HF_HUB_DISABLE_XET"))
        assertTrue(script.contains("HF_XET_HIGH_PERFORMANCE"))
        assertTrue(script.contains("/opt/hf4all-site/sitecustomize.py"))
        assertTrue(script.contains("launch_native_space"))
        assertTrue(script.contains("launch_docker"))
        assertTrue(script.contains("HF4ALL_READY"))
        assertTrue(script.contains("HF4ALL_FILES_READY"))

        // Verify File Manager Only exits before HF, GPU, model, Civitai, and Docker steps
        val filesOnlyExitIdx = script.indexOf("HF4ALL_FILES_READY")
        val mainFlowIdx = script.indexOf("# --- Main flow ---")
        val mainSection = script.substring(mainFlowIdx)
        val filesBranchIdx = mainSection.indexOf("HF4ALL_FILES_READY")
        val hfCliCallIdx = mainSection.indexOf("ensure_hf_cli")
        assertTrue(filesOnlyExitIdx > 0)
        assertTrue(filesBranchIdx in 1 until hfCliCallIdx)
    }

    @Test
    fun `embedded remote manage resource exposes doctor status logs stop restart and bucket sync`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val script = context.resources.openRawResource(R.raw.remote_manage)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

        assertTrue(script.contains("doctor_cmd"))
        assertTrue(script.contains("status_cmd"))
        assertTrue(script.contains("logs_cmd"))
        assertTrue(script.contains("stop_cmd"))
        assertTrue(script.contains("restart_cmd"))
        assertTrue(script.contains("prepare_bucket"))
        assertTrue(script.contains("sync_back_cmd"))
    }
}
