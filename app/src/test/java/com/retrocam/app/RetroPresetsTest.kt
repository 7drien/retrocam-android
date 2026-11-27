package com.retrocam.app

import com.retrocam.app.model.AspectMode
import com.retrocam.app.model.CameraEra
import com.retrocam.app.model.InstagramFilter
import com.retrocam.app.model.RetroSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RetroPresetsTest {
    @Test
    fun allCameraErasAndFiltersConfigured() {
        assertEquals(3, CameraEra.entries.size)
        assertEquals(13, InstagramFilter.entries.size)
        assertEquals(3, AspectMode.entries.size)
    }

    @Test
    fun allLutBinaryAssetsExistWithExactSize() {
        val lutDir = File("src/main/assets/luts")
        val expectedBytes = 33L * 33L * 33L * 4L
        InstagramFilter.entries.filter { it.hasLut }.forEach { flt ->
            val file = File(lutDir, "${flt.key}.bin")
            assertTrue("Missing LUT asset: ${file.path}", file.exists())
            assertEquals("Invalid LUT size for ${flt.key}", expectedBytes, file.length())
        }
    }

    @Test
    fun defaultSettingsValid() {
        val s = RetroSettings()
        assertEquals(CameraEra.RETRO_2011, s.camera)
        assertEquals(InstagramFilter.NONE, s.filter)
        assertEquals(100f, s.filterIntensity, 0.01f)
    }
}
