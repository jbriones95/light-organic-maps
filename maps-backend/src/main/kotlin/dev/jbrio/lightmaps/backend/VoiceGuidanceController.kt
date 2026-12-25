package dev.jbrio.lightmaps.backend

import android.util.Log
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.sound.TtsPlayer
import app.organicmaps.sdk.util.Config

/** Owns the voice-guidance preference and turn-by-turn speech. */
internal class VoiceGuidanceController(
    private val readEnabled: () -> Boolean,
    private val writeEnabled: (Boolean) -> Unit,
    private val updateSnapshot: (transform: (MapsSnapshot) -> MapsSnapshot) -> Unit,
    private val applyEnabled: (Boolean) -> Unit = ::applyEngineVoiceSetting,
    private val playGuidance: () -> Unit = ::playEngineVoiceGuidance,
    private val stopPlayback: () -> Unit = ::stopEngineVoicePlayback,
) {
    var enabled: Boolean = true
        private set

    fun load() {
        enabled = readEnabled()
        updateSnapshot { it.copy(voiceGuidanceEnabled = enabled) }
    }

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        writeEnabled(value)
        updateSnapshot { it.copy(voiceGuidanceEnabled = enabled) }
        applySetting()
        if (!value) stop()
    }

    fun applySetting() {
        applyEnabled(enabled)
    }

    fun speak() {
        if (!enabled) return
        playGuidance()
    }

    fun stop() {
        stopPlayback()
    }
}

private fun applyEngineVoiceSetting(enabled: Boolean) {
    runCatching { TtsPlayer.setEnabled(enabled) }
        .onFailure { Log.w("LightMaps", "Could not update voice guidance: ${it.message}") }
}

private fun playEngineVoiceGuidance() {
    val announcements = runCatching {
        Framework.nativeGenerateNotifications(Config.TTS.getAnnounceStreets())
    }.onFailure {
        Log.w("LightMaps", "Could not generate voice guidance: ${it.message}")
    }.getOrNull() ?: return
    if (announcements.isEmpty()) return
    Log.d("LightMaps", "Voice guidance (${TtsPlayer.getState()}): ${announcements.joinToString(" | ")}")
    runCatching { TtsPlayer.INSTANCE.playTurnNotifications(announcements) }
        .onFailure { Log.w("LightMaps", "Voice guidance failed: ${it.message}") }
}

private fun stopEngineVoicePlayback() {
    runCatching { TtsPlayer.INSTANCE.stop() }
}
