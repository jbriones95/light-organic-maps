package com.thelightphone.sdk

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Captures the phone's media playback (all apps using USAGE_MEDIA / GAME /
 * UNKNOWN) with Android's playback-capture API, so a tool can forward another
 * app's audio over a car link (Light Car's Android Auto media channel).
 *
 * Capture requires the user's screen-capture consent. Use
 * [rememberProjectionAudioLauncher] from a Composable to request it, and set
 * [listener] before starting to receive 48 kHz stereo 16-bit PCM chunks.
 */
object LightProjectionAudio {
    const val SAMPLE_RATE: Int = 48_000
    const val CHANNEL_COUNT: Int = 2

    fun interface PcmListener {
        /** [buffer] is reused after this call; copy what you keep. */
        fun onPcm(buffer: ByteArray, length: Int)
    }

    @Volatile
    var listener: PcmListener? = null

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    internal fun setActive(value: Boolean) {
        _active.value = value
    }

    internal fun emit(buffer: ByteArray, length: Int) {
        runCatching { listener?.onPcm(buffer, length) }
    }
}

/** Launches Android's screen-capture consent; on approval audio capture starts. */
class ProjectionAudioLauncher internal constructor(
    private val context: Context,
    private val launchIntent: (Intent) -> Unit,
) {
    fun launch() {
        val manager = context.getSystemService(MediaProjectionManager::class.java) ?: return
        runCatching { launchIntent(manager.createScreenCaptureIntent()) }
    }
}

@Composable
fun rememberProjectionAudioLauncher(): ProjectionAudioLauncher? {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val intent = Intent(context, LightProjectionAudioService::class.java).apply {
                action = LightProjectionAudioService.ACTION_START
                putExtra(LightProjectionAudioService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(LightProjectionAudioService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
    return remember(context, launcher) {
        ProjectionAudioLauncher(context) { launcher.launch(it) }
    }
}

/** Stops projection audio capture and its foreground service. */
fun SealedLightContext.stopProjectionAudioCapture() {
    runCatching { androidContext.stopService(Intent(androidContext, LightProjectionAudioService::class.java)) }
}

/**
 * Foreground service holding the MediaProjection token and the playback
 * AudioRecord. Declared by the SDK manifest; only tools that request the
 * consent and start it will ever run it.
 */
class LightProjectionAudioService : Service() {
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var captureThread: Thread? = null
    @Volatile private var running = false
    private val prefs by lazy { getSharedPreferences(MUTE_PREFS, MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        // Undo a mute left behind if the process was killed mid-drive.
        restorePhoneVolume()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager?.getNotificationChannel(CHANNEL_ID) == null) {
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Car audio", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCapture()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val notification = buildNotification()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                val code = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
                @Suppress("DEPRECATION")
                val data = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (data != null) startCapture(code, data)
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Light Car")
            .setContentText("Sending audio playback to the car")
            .setOngoing(true)
            .build()
    }

    // RECORD_AUDIO is checked by the projection-audio launcher; the builder
    // below is also wrapped in runCatching for a revoked permission.
    @SuppressLint("MissingPermission")
    private fun startCapture(resultCode: Int, data: Intent) {
        stopCapture()
        val manager = getSystemService(MediaProjectionManager::class.java) ?: return
        val granted = runCatching { manager.getMediaProjection(resultCode, data) }
            .onFailure { Log.w(TAG, "getMediaProjection failed", it) }
            .getOrNull() ?: return
        projection = granted
        granted.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    if (projection === granted) {
                        stopCapture()
                        stopSelf()
                    }
                }
            },
            Handler(Looper.getMainLooper()),
        )

        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(granted).apply {
            addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            addMatchingUsage(AudioAttributes.USAGE_GAME)
            addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
        }.build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(LightProjectionAudio.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(
            LightProjectionAudio.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val chunkBytes = 3_840 // 20 ms stereo 16-bit at 48 kHz
        val bufferSize = maxOf(minBuffer, chunkBytes * 4)
        val audioRecord = runCatching {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setBufferSizeInBytes(bufferSize)
                .build()
        }.getOrNull()
        if (audioRecord == null || audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "playback capture AudioRecord unavailable (minBuffer=$minBuffer)")
            audioRecord?.release()
            stopCapture()
            stopSelf()
            return
        }
        if (runCatching { audioRecord.startRecording() }.onFailure { Log.w(TAG, "AudioRecord start failed", it) }.isFailure) {
            audioRecord.release()
            stopCapture()
            stopSelf()
            return
        }
        record = audioRecord
        running = true
        LightProjectionAudio.setActive(true)
        // Playback capture taps the app mix before media volume is applied, so
        // muting the stream keeps the car copy unchanged but silences the phone.
        mutePhone()
        Log.i(TAG, "audio capture started: 48000 Hz stereo, chunk=$chunkBytes B")
        captureThread = thread(isDaemon = true, name = "LightCarAudioCapture") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buffer = ByteArray(chunkBytes)
            var chunks = 0
            while (running) {
                val read = audioRecord.read(buffer, 0, buffer.size)
                if (read > 0) {
                    LightProjectionAudio.emit(buffer, read)
                    chunks++
                    if (chunks <= 2 || chunks % 50 == 0) {
                        Log.i(TAG, "captured chunk=$chunks bytes=$read rms=${rms(buffer, read)}")
                    }
                } else if (read < 0) {
                    Log.w(TAG, "AudioRecord read failed: $read")
                    break
                }
            }
        }
    }

    private fun stopCapture() {
        running = false
        captureThread?.let { thread ->
            if (thread !== Thread.currentThread()) runCatching { thread.join(500) }
        }
        captureThread = null
        record?.let { rec ->
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
        record = null
        projection?.let { proj ->
            runCatching { proj.stop() }
        }
        projection = null
        if (LightProjectionAudio.active.value) {
            Log.i(TAG, "audio capture stopped")
        }
        LightProjectionAudio.setActive(false)
        restorePhoneVolume()
    }

    private fun mutePhone() {
        if (prefs.contains(MUTE_VOLUME_KEY)) return
        val audio = getSystemService(AudioManager::class.java) ?: return
        val before = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: return
        if (before <= 0) return
        // Save first, synchronously, so a crash cannot leave the phone silent.
        prefs.edit().putInt(MUTE_VOLUME_KEY, before).commit()
        val muted = runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0) }.isSuccess
        if (muted) {
            Log.i(TAG, "phone media volume muted while car audio is active (was $before)")
        } else {
            prefs.edit().remove(MUTE_VOLUME_KEY).apply()
            Log.w(TAG, "could not mute phone media volume")
        }
    }

    private fun restorePhoneVolume() {
        if (!prefs.contains(MUTE_VOLUME_KEY)) return
        val before = prefs.getInt(MUTE_VOLUME_KEY, 0)
        prefs.edit().remove(MUTE_VOLUME_KEY).apply()
        val audio = getSystemService(AudioManager::class.java) ?: return
        runCatching {
            // Only restore if it is still the 0 we set; a user's own change wins.
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != 0) return@runCatching
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, before, 0)
            Log.i(TAG, "phone media volume restored to $before")
        }
    }

    private fun rms(buffer: ByteArray, length: Int): Int {
        var sum = 0.0
        var count = 0
        var i = 0
        while (i + 1 < length) {
            val sample = (((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)).toShort()).toInt()
            sum += sample.toDouble() * sample
            count++
            i += 2
        }
        if (count == 0) return 0
        return kotlin.math.sqrt(sum / count).toInt()
    }

    companion object {
        private const val TAG = "LightProjectionAudio"
        const val ACTION_START = "com.thelightphone.sdk.action.START_PROJECTION_AUDIO"
        const val ACTION_STOP = "com.thelightphone.sdk.action.STOP_PROJECTION_AUDIO"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "light-car-audio"
        private const val NOTIFICATION_ID = 0x0CAB
        private const val MUTE_PREFS = "light_car_phone_mute"
        private const val MUTE_VOLUME_KEY = "media_volume_before_car"
    }
}
