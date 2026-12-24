package com.thelightphone.sdk

/**
 * One-shot hand-off from [LightUsbAttachActivity] to the tool UI: an
 * Android Auto accessory just attached and the tool was brought forward, so
 * the first screen that can should open it immediately (a head unit resets the
 * link if nothing answers its version request).
 */
object LightUsbAttachment {
    @Volatile
    private var pending = false

    fun notifyAttached() {
        pending = true
    }

    /** True once per attachment. */
    fun consume(): Boolean {
        val wasPending = pending
        pending = false
        return wasPending
    }
}
