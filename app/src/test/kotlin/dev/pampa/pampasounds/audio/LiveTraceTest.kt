package dev.pampa.pampasounds.audio

import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.LevelSecond
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTraceTest {

  private fun second(index: Int, aEq: Double, cEq: Double, zEq: Double) = LevelSecond(
    index = index,
    eqDb = doubleArrayOf(aEq, cEq, zEq),
    fastMaxDb = doubleArrayOf(aEq + 3, cEq + 3, zEq + 3),
    fastMinDb = doubleArrayOf(aEq - 3, cEq - 3, zEq - 3),
    peakDb = zEq + 6,
  )

  @Test
  fun `snapshots isolate A, C and Z weightings and clear resets size`() {
    val trace = LiveTrace()
    trace.append(second(0, -40.0, -35.0, -30.0))
    trace.append(second(1, -42.0, -37.0, -32.0))

    val a = trace.snapshot(FrequencyWeighting.A)
    val c = trace.snapshot(FrequencyWeighting.C)
    val z = trace.snapshot(FrequencyWeighting.Z)

    assertEquals(2, a.size)
    assertEquals(-40f, a.eq[0], 1e-4f)
    assertEquals(-37f, a.max[0], 1e-4f)
    assertEquals(-43f, a.min[0], 1e-4f)
    assertEquals(-35f, c.eq[0], 1e-4f)
    assertEquals(-32f, z.eq[1], 1e-4f)

    trace.clear()
    assertEquals(0, trace.snapshot(FrequencyWeighting.A).size)
  }

  @Test
  fun `grows cleanly past initial one-hour capacity`() {
    val trace = LiveTrace()
    val total = 3_700
    for (i in 0 until total) {
      trace.append(second(i, -50.0 + (i % 10), -45.0, -40.0))
    }
    val snap = trace.snapshot(FrequencyWeighting.A)
    assertEquals(total, snap.size)
    assertEquals(-50f, snap.eq[0], 1e-4f)
    assertEquals(-50f + ((total - 1) % 10), snap.eq[total - 1], 1e-4f)
  }
}
