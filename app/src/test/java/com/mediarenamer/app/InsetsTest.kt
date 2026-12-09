package com.mediarenamer.app
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InsetsTest {
    @Test fun android15AddsInsetsOnce() { assertTrue(Insets.needsManualInsets(35)); assertEquals(24 + 80, Insets.padding(35, 24, 80)) }
    @Test fun olderVersionsDoNotDoublePad() { assertFalse(Insets.needsManualInsets(34)); assertEquals(24, Insets.padding(26, 24, 80)); assertEquals(24, Insets.padding(34, 24, 80)) }
    @Test fun negativeInsetIgnored() { assertEquals(24, Insets.padding(35, 24, -5)) }
}
