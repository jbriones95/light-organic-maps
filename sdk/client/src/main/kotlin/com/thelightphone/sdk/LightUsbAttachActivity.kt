package com.thelightphone.sdk

import android.app.Activity
import android.content.Intent
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.util.Log

/**
 * Receives `USB_ACCESSORY_ATTACHED` when a head unit switches the phone into
 * accessory mode, then brings the tool forward.
 *
 * Android only delivers accessory attachment (with permission granted) to an
 * activity that matches the accessory filter, which is why this exists in the
 * SDK's manifest rather than being handled by the tool.
 */
class LightUsbAttachActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forward(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        forward(intent)
        finish()
    }

    private fun forward(intent: Intent?) {
        val accessory = runCatching {
            intent?.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        }.getOrNull()
        Log.i(TAG, "USB accessory attached: ${accessory?.manufacturer}/${accessory?.model}")
        if (accessory != null) LightUsbAttachment.notifyAttached()
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(launch) }
        }
    }

    private companion object {
        const val TAG = "LightUsb"
    }
}
