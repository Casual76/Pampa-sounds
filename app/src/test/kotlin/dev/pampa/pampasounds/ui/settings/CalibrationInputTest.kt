package dev.pampa.pampasounds.ui.settings

import dev.antigravity.fluidengine.ui.fluid.FluidPromptValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalibrationInputTest {

  @Test
  fun `blank input is incomplete`() {
    assertEquals(CalibrationVerdict.Incomplete, validateCalibrationInput("", appReading = 60.0))
    assertEquals(CalibrationVerdict.Incomplete, validateCalibrationInput("   ", appReading = 60.0))
  }

  @Test
  fun `accepts both comma and dot decimal separators`() {
    assertEquals(CalibrationVerdict.Valid, validateCalibrationInput("54,3", appReading = 52.0))
    assertEquals(CalibrationVerdict.Valid, validateCalibrationInput("54.3", appReading = 52.0))
    assertEquals(CalibrationVerdict.Valid, validateCalibrationInput("54,", appReading = 52.0))
  }

  @Test
  fun `enforces 20 to 140 dB reference range`() {
    assertEquals(CalibrationVerdict.Valid, validateCalibrationInput("20", appReading = 30.0))
    assertEquals(CalibrationVerdict.Valid, validateCalibrationInput("140", appReading = 30.0))
    assertEquals(CalibrationVerdict.Invalid(CalibrationError.OutOfRange), validateCalibrationInput("19,9", appReading = 30.0))
    assertEquals(CalibrationVerdict.Invalid(CalibrationError.OutOfRange), validateCalibrationInput("140,1", appReading = 30.0))
  }

  @Test
  fun `reports non-numeric input and maps localized message`() {
    assertEquals(CalibrationVerdict.Invalid(CalibrationError.NotANumber), validateCalibrationInput("abc", appReading = 30.0))
    val mapped = calibrationValidation("abc", appReading = 30.0) { "err:${it.name}" }
    assertEquals(FluidPromptValidation.Invalid("err:NotANumber"), mapped)
  }

  @Test
  fun `requires a valid current app reading`() {
    assertEquals(CalibrationVerdict.Invalid(CalibrationError.NoAppReading), validateCalibrationInput("54,3", appReading = null))
    assertEquals(CalibrationVerdict.Invalid(CalibrationError.NoAppReading), validateCalibrationInput("54,3", appReading = Double.NaN))
  }

  @Test
  fun `parseReference parses comma and dot and rejects text`() {
    assertEquals(54.3, parseReference("54,3")!!, 1e-9)
    assertEquals(54.3, parseReference(" 54.3 ")!!, 1e-9)
    assertNull(parseReference("fifty"))
    assertNull(parseReference(""))
  }
}
