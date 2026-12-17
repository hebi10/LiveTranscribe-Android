package com.charles.livecaptionn.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionFooterTest {
    @Test fun compactAndLargeTextLayoutsKeepThePickerInMore() {
        assertTrue(showSplitPickerBar(320f, 300f, 1f))
        assertFalse(showSplitPickerBar(319f, 300f, 1f))
        assertFalse(showSplitPickerBar(320f, 299f, 1f))
        assertFalse(showSplitPickerBar(320f, 300f, 1.6f))
        assertTrue(showSplitPickerBar(600f, 440f, 1.6f))
    }
}
