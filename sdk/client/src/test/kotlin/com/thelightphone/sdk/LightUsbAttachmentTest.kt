package com.thelightphone.sdk

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LightUsbAttachmentTest {

    @Test
    fun `an attachment is handed off once`() {
        // Drain anything another test left behind.
        LightUsbAttachment.consume()
        assertFalse(LightUsbAttachment.consume())
        LightUsbAttachment.notifyAttached()
        assertTrue(LightUsbAttachment.consume())
        assertFalse(LightUsbAttachment.consume())
    }
}
