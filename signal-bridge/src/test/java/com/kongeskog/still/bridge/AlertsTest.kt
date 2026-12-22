package com.kongeskog.still.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertsTest {
    private fun on(p: Pulses) = p.timings.filterIndexed { i, _ -> i % 2 == 1 }

    @Test fun `off does not vibrate`() {
        VibrationPattern.entries.forEach { assertNull(pulses(VibrationStrength.Off, it, call = true)) }
    }

    @Test fun `stronger is harder and longer`() {
        for (pattern in VibrationPattern.entries) for (call in listOf(false, true)) {
            val by = VibrationStrength.entries.drop(1).map { pulses(it, pattern, call)!! }
            by.zipWithNext { weaker, stronger ->
                assertTrue(stronger.amplitude > weaker.amplitude)
                assertTrue(on(stronger).sum() > on(weaker).sum())
            }
            assertTrue(by.all { it.amplitude in 1..255 })
        }
    }

    @Test fun `patterns have their beats`() {
        fun beats(p: VibrationPattern) = on(pulses(VibrationStrength.Medium, p, call = false)!!)
        assertEquals(listOf(1, 1, 2, 3), VibrationPattern.entries.map { beats(it).size })
        assertTrue(beats(VibrationPattern.Long).single() > beats(VibrationPattern.Short).single())
    }

    @Test fun `only a call ends with a pause before it starts over`() {
        val message = pulses(VibrationStrength.Light, VibrationPattern.Double, call = false)!!
        val call = pulses(VibrationStrength.Light, VibrationPattern.Double, call = true)!!
        assertEquals(0, message.timings.size % 2)
        assertEquals(1, call.timings.size % 2)
        assertEquals(1000L, call.timings.last())
    }

    @Test fun `each switch and content is its own`() {
        for (kind in AlertKind.entries) {
            val off = Settings().withNotifies(kind, false)
            assertEquals(AlertKind.entries - kind, AlertKind.entries.filter { off.notifies(it) })
            val hidden = Settings().withShows(kind, Preview.Nothing)
            assertEquals(listOf(kind), AlertKind.entries.filter { hidden.shows(it) == Preview.Nothing })
        }
    }
}
