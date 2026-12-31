package com.toanbb.autokitopen

import com.toanbb.autokitopen.video.selectSoftwareAvcCodecName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoDecoderSelectTest {
    @Test
    fun prefersGoogleOmxOverAllwinner() {
        val codecs = listOf(
            "OMX.allwinner.video.decoder.avc",
            "OMX.google.h264.decoder"
        )
        assertEquals("OMX.google.h264.decoder", selectSoftwareAvcCodecName(codecs))
    }

    @Test
    fun picksC2AndroidWhenGoogleOmxAbsent() {
        val codecs = listOf(
            "OMX.allwinner.video.decoder.avc",
            "c2.android.avc.decoder"
        )
        assertEquals("c2.android.avc.decoder", selectSoftwareAvcCodecName(codecs))
    }

    @Test
    fun returnsNullWhenOnlyHardwareCodecsExist() {
        val codecs = listOf(
            "OMX.allwinner.video.decoder.avc",
            "OMX.MTK.VIDEO.DECODER.AVC"
        )
        assertNull(selectSoftwareAvcCodecName(codecs))
    }
}
