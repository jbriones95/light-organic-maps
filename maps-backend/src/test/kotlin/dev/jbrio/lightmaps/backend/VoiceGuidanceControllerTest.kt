package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VoiceGuidanceControllerTest {
    private class Effects {
        val applied = mutableListOf<Boolean>()
        var plays = 0
        var stops = 0
    }

    private fun controller(
        stored: Boolean = true,
        effects: Effects = Effects(),
        onSnapshot: (Boolean) -> Unit = {},
    ): Pair<VoiceGuidanceController, MutableList<Boolean>> {
        val writes = mutableListOf<Boolean>()
        val controller = VoiceGuidanceController(
            readEnabled = { stored },
            writeEnabled = { writes += it },
            updateSnapshot = { transform ->
                val current = MapsSnapshot().let(transform)
                onSnapshot(current.voiceGuidanceEnabled)
                current
            },
            applyEnabled = { effects.applied += it },
            playGuidance = { effects.plays++ },
            stopPlayback = { effects.stops++ },
        )
        return controller to writes
    }

    @Test
    fun `load applies the persisted choice to the snapshot`() {
        val effects = Effects()
        var snapshotValue: Boolean? = null
        val (controller, writes) = controller(stored = false, effects = effects, onSnapshot = { snapshotValue = it })
        controller.load()
        assertFalse(controller.enabled)
        assertEquals(false, snapshotValue)
        assertTrue(writes.isEmpty())
        assertTrue(effects.applied.isEmpty())
    }

    @Test
    fun `setEnabled persists, updates the snapshot and applies the engine setting`() {
        val effects = Effects()
        var snapshotValue: Boolean? = null
        val (controller, writes) = controller(stored = true, effects = effects, onSnapshot = { snapshotValue = it })
        controller.load()
        controller.setEnabled(false)
        assertFalse(controller.enabled)
        assertEquals(listOf(false), writes)
        assertEquals(false, snapshotValue)
        assertEquals(listOf(false), effects.applied)
        assertEquals(1, effects.stops)

        controller.setEnabled(false)
        assertEquals(listOf(false), writes)
        assertEquals(1, effects.stops)
    }

    @Test
    fun `speak is silent when disabled and forwards to playback when enabled`() {
        val effects = Effects()
        val (controller, _) = controller(stored = true, effects = effects)
        controller.load()
        controller.speak()
        assertEquals(1, effects.plays)
        controller.setEnabled(false)
        controller.speak()
        assertEquals(1, effects.plays)
    }
}
