package com.charles.livecaptionn.comic

import com.charles.livecaptionn.settings.TranslationDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicReadingTimeTest {
    @Test fun onlyActiveReadingAccumulatesEvenWhenPausedPastThirtyMinutes() {
        val time = ComicReadingTime(10_000L, TranslationDuration.fromMinutes(60))
        time.visible(true, 10_000L)
        time.pause(true, 190_000L)
        time.visible(false, 200_000L)
        time.visible(true, 240_000L)
        assertFalse(time.reading)
        assertEquals("03:00", comicTime(time.used(310_000L)))
        time.pause(false, 310_000L)
        assertTrue(time.reading)
        assertEquals("04:00", comicTime(time.used(370_000L)))
        time.pause(true, 370_000L)
        assertEquals("54:00", comicTime(time.remaining(370_000L)))
        assertEquals("04:00", comicTime(time.used(1_810_010L)))
        time.pause(false, 1_820_000L)
        assertEquals("05:00", comicTime(time.used(1_880_000L)))
    }

    @Test fun aPageFailureStopsTheClockButAllowsTheNextPage() {
        val time = ComicReadingTime(0)
        time.visible(true, 1_000)
        time.failed(true, 2_500)
        assertTrue(time.reading)
        assertEquals(1_500L, time.used(9_000))
        time.failed(false, 10_000)
        time.visible(false, 12_000)
        time.visible(false, 13_000)
        assertEquals(3_500L, time.used(20_000))
        time.visible(true, 20_000)
        assertEquals(4_000L, time.used(20_500))
    }

    @Test fun repeatedVisibilityEventsDoNotResetTheSelectedDeadline() {
        val time = ComicReadingTime(9_000, TranslationDuration.fromMinutes(90))
        time.visible(true, 10_000)
        time.visible(true, 11_000)
        time.pause(false, 11_500)
        assertEquals(2_000L, time.used(12_000))
        assertEquals("33:10", comicTime(time.used(2_000_000)))
        assertEquals("65:00", comicTime(time.used(3_910_000)))
        assertEquals("89:59", comicTime(time.used(6_000_000)))
        assertEquals(0L, time.remaining(6_000_000))
        assertEquals("00:00", comicTime(ComicReadingTime(2_000_000).used(2_000_000)))
    }

    @Test fun defaultExpiryIsThirtyMinutesEvenIfReadingIsPaused() {
        val time = ComicReadingTime(5_000)
        time.visible(true, 5_000)
        time.pause(true, 65_000)
        assertEquals(1L, time.remaining(1_804_999))
        assertEquals(0L, time.remaining(1_805_000))
        assertEquals("01:00", comicTime(time.used(1_805_000)))
    }
}
