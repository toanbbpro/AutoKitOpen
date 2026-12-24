package com.toanbb.autokitopen

import com.toanbb.autokitopen.video.fitSize
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoFitTest {
    @Test
    fun letterboxWideVideoIn1024x600() {
        assertEquals(1024 to 576, fitSize(1024, 600, 1920, 1080))
    }

    @Test
    fun pillarboxNarrowerVideoIn1024x600() {
        assertEquals(1000 to 600, fitSize(1024, 600, 800, 480))
    }

    @Test
    fun exactMatchAndInvalidVideoSize() {
        assertEquals(1024 to 600, fitSize(1024, 600, 1024, 600))
        assertEquals(1024 to 600, fitSize(1024, 600, 0, 480))
        assertEquals(1024 to 600, fitSize(1024, 600, 800, 0))
    }
}
