package dev.pampa.pampasounds.ui.settings

import dev.antigravity.fluidengine.ui.fluid.FluidPromptValidation

/** Sensible reading range of a reference sound level meter (dB). */
internal val ReferenceRangeDb = 20.0..140.0

/** Typed error for reference-meter calibration input, mapped to localized strings in the UI. */
internal enum class CalibrationError {
  NotANumber,
  OutOfRange,
  NoAppReading,
}

internal sealed interface CalibrationVerdict {
  data object Incomplete : CalibrationVerdict
  data object Valid : CalibrationVerdict
  data class Invalid(val error: CalibrationError) : CalibrationVerdict
}

/** Parses a number typed with either comma or decimal point; null if invalid. */
internal fun parseReference(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()

/** Pure validation of reference-meter input independent of Android string resources. */
internal fun validateCalibrationInput(text: String, appReading: Double?): CalibrationVerdict {
  if (text.isBlank()) return CalibrationVerdict.Incomplete
  val reference = parseReference(text)
    ?: return CalibrationVerdict.Invalid(CalibrationError.NotANumber)
  if (reference !in ReferenceRangeDb) {
    return CalibrationVerdict.Invalid(CalibrationError.OutOfRange)
  }
  if (appReading == null || appReading.isNaN()) {
    return CalibrationVerdict.Invalid(CalibrationError.NoAppReading)
  }
  return CalibrationVerdict.Valid
}

/** Adapts [validateCalibrationInput] to [FluidPromptValidation] with localized error messages. */
internal fun calibrationValidation(
  text: String,
  appReading: Double?,
  errorMessage: (CalibrationError) -> String,
): FluidPromptValidation = when (val verdict = validateCalibrationInput(text, appReading)) {
  CalibrationVerdict.Incomplete -> FluidPromptValidation.Incomplete
  CalibrationVerdict.Valid -> FluidPromptValidation.Valid
  is CalibrationVerdict.Invalid -> FluidPromptValidation.Invalid(errorMessage(verdict.error))
}
