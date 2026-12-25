package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.PictureSize
import org.junit.Assert.assertEquals
import org.junit.Test

class PictureSizeTest {
    @Test fun `the screen's own size when the encoder keeps up`() {
        assertEquals(2400 to 1080, PictureSize.of(2400, 1080) { _, _ -> true })
        assertEquals(1280 to 2772, PictureSize.of(1280, 2772) { _, _ -> true })
        assertEquals(1080 to 2340, PictureSize.of(1079, 2340) { _, _ -> true })
    }

    @Test fun `smaller in the same shape when it does not`() {
        assertEquals(1920 to 864, PictureSize.of(2400, 1080) { x, _ -> x <= 1920 })
        assertEquals(886 to 1920, PictureSize.of(1280, 2772) { x, y -> x * y <= 1920 * 1080 })
    }

    @Test fun `the smallest when nothing is known to work, and never larger than the screen`() {
        assertEquals(1280 to 576, PictureSize.of(2400, 1080) { _, _ -> false })
        assertEquals(1024 to 600, PictureSize.of(1024, 600) { _, _ -> false })
    }

    @Test fun `a typed size, and a smaller one when the encoder does not keep up`() {
        assertEquals(1000 to 450, PictureSize.of(2400, 1080, 1000) { _, _ -> true })
        assertEquals(1600 to 720, PictureSize.of(2400, 1080, 1702) { x, _ -> x <= 1600 })
    }
}
