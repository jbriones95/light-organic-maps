package com.thelightphone.sdk

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * USB accessory (Android Open Accessory) access for tools.
 *
 * The Light SDK does not otherwise expose USB. This wrapper lives in the SDK
 * so tools never need `getSystemService` or a raw [Context]. The Light Phone
 * III declares `android.hardware.usb.accessory`, which is the mode a car head
 * unit uses when it acts as the USB host.
 */
class LightUsb internal constructor(private val context: Context) {

    private val manager: UsbManager
        get() = context.getSystemService(Context.USB_SERVICE) as UsbManager

    /** The accessory currently attached, if any. */
    val attachedAccessory: LightUsbAccessory?
        get() = manager.accessoryList?.firstOrNull()?.let { accessory ->
            LightUsbAccessory(
                manufacturer = accessory.manufacturer,
                model = accessory.model,
                description = accessory.description,
                version = accessory.version,
            )
        }

    /**
     * Requests permission if needed and opens the attached accessory.
     * Returns null when nothing is attached, permission is denied, or the
     * accessory cannot be opened.
     */
    suspend fun openAccessory(timeoutMs: Long = 10_000): LightUsbAccessoryConnection? {
        val accessory = manager.accessoryList?.firstOrNull()
        if (accessory == null) {
            Log.i(TAG, "openAccessory: no accessory attached")
            return null
        }
        if (!isAndroidAuto(accessory.model)) {
            Log.i(TAG, "openAccessory: not an Android Auto unit: ${accessory.manufacturer}/${accessory.model}")
            return null
        }
        Log.i(TAG, "openAccessory: ${accessory.manufacturer}/${accessory.model}")
        if (!manager.hasPermission(accessory)) {
            Log.i(TAG, "openAccessory: requesting permission")
            if (!requestPermission(accessory, timeoutMs)) {
                Log.w(TAG, "openAccessory: permission denied or timed out")
                return null
            }
        }
        var connection = runCatching { manager.openAccessory(accessory) }.getOrNull()
        if (connection == null) {
            Log.w(TAG, "openAccessory failed, retrying in 500 ms")
            kotlinx.coroutines.delay(500)
            connection = runCatching { manager.openAccessory(accessory) }.getOrNull()
        }
        Log.i(TAG, "openAccessory: opened=${connection != null}")
        return connection?.let { UsbConnection(it) }
    }

    private suspend fun requestPermission(accessory: UsbAccessory, timeoutMs: Long): Boolean {
        val granted = CompletableDeferred<Boolean>()
        val action = "${context.packageName}.USB_ACCESSORY_PERMISSION"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent?.action == action && !granted.isCompleted) {
                    val allowed = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    Log.i(TAG, "USB permission broadcast: granted=$allowed")
                    granted.complete(allowed)
                }
            }
        }
        context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        return try {
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                0,
                Intent(action).setPackage(context.packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            manager.requestPermission(accessory, pendingIntent)
            withTimeoutOrNull(timeoutMs) { granted.await() } ?: false
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    private class UsbConnection(
        private val descriptor: ParcelFileDescriptor,
    ) : LightUsbAccessoryConnection {
        override val inputStream: InputStream = FileInputStream(descriptor.getFileDescriptor())
        override val outputStream: OutputStream = FileOutputStream(descriptor.getFileDescriptor())

        override fun close() {
            runCatching { descriptor.close() }
        }
    }
}

data class LightUsbAccessory(
    val manufacturer: String?,
    val model: String?,
    val description: String?,
    val version: String?,
) {
    fun label(): String =
        listOfNotNull(manufacturer, model).joinToString(" ").ifBlank { "USB accessory" }
}

/** Accessory model strings a car head unit sends when it enters accessory mode. */
val ANDROID_AUTO_ACCESSORY_MODELS: Set<String> =
    setOf("Android Auto", "Android Open Automotive Protocol")

fun isAndroidAuto(model: String?): Boolean = model in ANDROID_AUTO_ACCESSORY_MODELS

/** Byte streams of an open USB accessory connection. */
interface LightUsbAccessoryConnection {
    val inputStream: InputStream
    val outputStream: OutputStream
    fun close()
}

private const val TAG = "LightUsb"
