package dev.pampa.pampasounds.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonSize
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassPreference
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidPromptAlert
import dev.antigravity.fluidengine.ui.fluid.FluidRowValue
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSegmentedControl
import dev.antigravity.fluidengine.ui.fluid.FluidSlider
import dev.antigravity.fluidengine.ui.fluid.FluidTextStyles
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.fluidAppearanceSection
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidLicensesSection
import dev.antigravity.fluidengine.ui.fluid.fluidUpdateSection
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.BuildConfig
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.dsp.Calibration
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.TimeWeighting
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.labelRes
import dev.pampa.pampasounds.ui.format.shortLabel
import dev.pampa.pampasounds.ui.theme.PampaSoundsBrand
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Immutable
private data class SettingsMeterSlice(
  val isMeasuring: Boolean = false,
  val source: CaptureSource? = null,
)

@Composable
fun SettingsScreen(container: AppContainer) {
  val prefs by container.meterSettings.preferences.collectAsStateWithLifecycle(initialValue = MeterPreferences())
  val engineSettings by container.engineSettings.settings.collectAsStateWithLifecycle(initialValue = EngineSettings())
  val appearanceOrigin by container.engineSettings.appearanceOrigin.collectAsStateWithLifecycle(initialValue = null)
  val meterSlice by remember(container) {
    container.meterEngine.state.map { SettingsMeterSlice(isMeasuring = it.isMeasuring, source = it.source) }
      .distinctUntilChanged()
  }.collectAsStateWithLifecycle(initialValue = SettingsMeterSlice())
  val scope = rememberCoroutineScope()
  val locale = fluidFormatLocale()
  var calibrating by remember { mutableStateOf(false) }

  var draftTrim by remember { mutableStateOf<Float?>(null) }
  var draftGlass by remember { mutableStateOf<Float?>(null) }
  val glassUpdates = remember { MutableStateFlow<Float?>(null) }
  LaunchedEffect(container) {
    glassUpdates.filterNotNull().collectLatest { pref ->
      delay(40)
      container.engineSettings.updateFromApp { it.copy(glassPreference = pref) }
      draftGlass = null
    }
  }
  val trim = draftTrim?.toDouble() ?: prefs.trimDb
  val trimRange = Calibration.TRIM_RANGE_DB.toFloat()
  val source = meterSlice.source
  val trimLabel = "${if (trim > 0) "+" else ""}${formatDb(trim, locale = locale)} dB"
  val trimZeroLabel = stringResource(R.string.settings_trim_zero)
  val trimDirectionLabel = when {
    trim == 0.0 -> trimZeroLabel
    trim > 0 -> stringResource(R.string.settings_trim_higher)
    else -> stringResource(R.string.settings_trim_lower)
  }

  FluidScreen(
    title = stringResource(R.string.settings_title),
    subtitle = stringResource(R.string.settings_subtitle),
    ambient = remember { FluidAmbient(tone = FluidHeroTone.Tertiary) },
  ) {
    item(key = "calibration-header") {
      FluidSectionHeader(
        title = stringResource(R.string.settings_section_calibration),
        detail = stringResource(R.string.settings_section_calibration_detail),
      )
    }
    item(key = "calibration") {
      FluidCard(glass = true) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            text = trimLabel,
            style = FluidTextStyles.numeric,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = trimDirectionLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        FluidSlider(
          value = trim.toFloat().coerceIn(-trimRange, trimRange),
          onValueChange = { draftTrim = (it * 10f).roundToInt() / 10f },
          valueRange = -trimRange..trimRange,
          snapValues = listOf(0f),
          snapThreshold = 0.01f,
          contentDescription = stringResource(R.string.settings_trim_slider_cd),
          stateDescription = if (trim == 0.0) trimZeroLabel else trimLabel,
          onValueChangeFinished = {
            val value = draftTrim ?: return@FluidSlider
            scope.launch {
              container.meterSettings.setTrim(value.toDouble())
              draftTrim = null
            }
          },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          for (step in listOf(-1.0, -0.1, 0.1, 1.0)) {
            FluidButton(
              text = (if (step > 0) "+" else "−") + formatDb(abs(step), locale = locale),
              onClick = { scope.launch { container.meterSettings.setTrim(prefs.trimDb + step) } },
              style = FluidButtonStyle.Tinted,
              size = FluidButtonSize.Small,
              modifier = Modifier.weight(1f),
              grip = FluidPressGrip.YieldsToScroll,
            )
          }
        }
      }
    }
    item(key = "calibration-actions") {
      FluidListGroup(glass = true) {
        FluidListRow(
          title = stringResource(R.string.settings_calibrate_ref_title),
          subtitle = stringResource(
            if (meterSlice.isMeasuring) R.string.settings_calibrate_ref_measuring else R.string.settings_calibrate_ref_idle,
          ),
          onClick = if (meterSlice.isMeasuring) ({ calibrating = true }) else null,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.settings_reset_trim_title),
          subtitle = stringResource(R.string.settings_reset_trim_subtitle),
          onClick = { scope.launch { container.meterSettings.setTrim(0.0) } },
          disclosure = false,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.settings_mic_in_use_title),
          subtitle = source?.let { stringResource(it.labelRes()) } ?: stringResource(R.string.settings_mic_in_use_idle),
          badge = source?.let { { FluidRowValue("${formatDb(Calibration.baseOffsetDb(it), locale = locale)} dB") } },
        )
      }
    }
    item(key = "calibration-note") {
      FluidSectionFootnote(
        stringResource(
          R.string.settings_calibration_footnote,
          formatDb(Calibration.UNPROCESSED_BASE_DB, locale = locale),
          formatDb(Calibration.baseOffsetDb(CaptureSource.VoiceRecognition), locale = locale),
        ),
      )
    }

    item(key = "meter-header") { FluidSectionHeader(title = stringResource(R.string.settings_section_meter)) }
    item(key = "meter") {
      val fastLabel = stringResource(R.string.label_fast)
      val slowLabel = stringResource(R.string.label_slow)
      FluidCard(glass = true) {
        Text(
          stringResource(R.string.settings_weighting_title),
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
        )
        FluidSegmentedControl(
          options = FrequencyWeighting.entries,
          selected = prefs.weighting,
          onSelect = { scope.launch { container.meterSettings.setWeighting(it) } },
          modifier = Modifier.fillMaxWidth(),
          label = { it.shortLabel() },
        )
        Text(
          stringResource(R.string.settings_weighting_help),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
          stringResource(R.string.settings_time_weighting_title),
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
        )
        FluidSegmentedControl(
          options = TimeWeighting.entries,
          selected = prefs.timeWeighting,
          onSelect = { scope.launch { container.meterSettings.setTimeWeighting(it) } },
          modifier = Modifier.fillMaxWidth(),
          label = { if (it == TimeWeighting.Fast) fastLabel else slowLabel },
        )
        Text(
          stringResource(R.string.settings_time_weighting_help),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    item(key = "meter-switches") {
      FluidListGroup(glass = true) {
        FluidToggleRow(
          title = stringResource(R.string.settings_keep_screen_on_title),
          subtitle = stringResource(R.string.settings_keep_screen_on_subtitle),
          checked = prefs.keepScreenOn,
          onCheckedChange = { scope.launch { container.meterSettings.setKeepScreenOn(it) } },
        )
      }
    }

    fluidAppearanceSection(
      settings = engineSettings,
      onSettingsChange = { next -> scope.launch { container.engineSettings.updateFromApp(engineSettings, next) } },
      brand = PampaSoundsBrand,
      glass = true,
      dynamicAccent = true,
      pureBlack = true,
      accent = true,
      haptics = true,
      glassPreference = draftGlass ?: engineSettings.glassPreference ?: FluidGlassPreference.Default,
      onGlassPreferenceChange = { pref ->
        draftGlass = pref
        glassUpdates.value = pref
      },
      glassMotionLight = prefs.glassMotionLight,
      onGlassMotionLightChange = { enabled ->
        scope.launch { container.meterSettings.setGlassMotionLight(enabled) }
      },
      shared = appearanceOrigin,
      onFollowShared = { scope.launch { container.engineSettings.followShared() } },
    )

    val update = container.updateController
    fluidUpdateSection(
      state = update.state,
      onCheck = update::check,
      onInstall = update::install,
      currentVersion = BuildConfig.VERSION_NAME,
      lastCheckedAtMillis = update.lastCheckedAtMillis,
      glass = true,
    )

    item(key = "about-header") { FluidSectionHeader(title = stringResource(R.string.settings_section_about)) }
    item(key = "about") {
      FluidListGroup(glass = true) {
        FluidListRow(
          title = stringResource(R.string.settings_about_package),
          subtitle = LocalContext.current.packageName,
        )
      }
    }
    fluidLicensesSection()
  }

  if (calibrating) {
    val currentState = container.meterEngine.state.value
    CalibrationDialog(
      currentReading = currentState.tick?.let { tick ->
        val w = prefs.weighting.ordinal
        dbfsToSpl(if (prefs.timeWeighting == TimeWeighting.Fast) tick.fastDb[w] else tick.slowDb[w], currentState.offsetDb)
      },
      unit = "dB(${prefs.weighting.shortLabel()})",
      onDismiss = { calibrating = false },
      onConfirm = { measured, reference ->
        calibrating = false
        scope.launch {
          container.meterSettings.setTrim(Calibration.trimForReference(prefs.trimDb, measured, reference))
        }
      },
    )
  }
}

/**
 * Reference-meter calibration dialog: freezes the current app reading when opened so the user can
 * compare it calmly against an external sound level meter.
 */
@Composable
private fun CalibrationDialog(
  currentReading: Double?,
  unit: String,
  onDismiss: () -> Unit,
  onConfirm: (measured: Double, reference: Double) -> Unit,
) {
  val frozen = remember { currentReading }
  val locale = fluidFormatLocale()
  val errNotNumber = stringResource(R.string.calibration_error_not_number)
  val errOutOfRange = stringResource(R.string.calibration_error_out_of_range)
  val errNoReading = stringResource(R.string.calibration_error_no_reading)

  FluidPromptAlert(
    title = stringResource(R.string.settings_calibrate_dialog_title),
    message = stringResource(R.string.settings_calibrate_dialog_message, unit, formatDb(frozen, locale = locale)),
    onDismissRequest = onDismiss,
    onConfirm = { text ->
      val reference = parseReference(text)
      if (frozen != null && reference != null) onConfirm(frozen, reference)
    },
    placeholder = stringResource(R.string.settings_calibrate_dialog_placeholder),
    confirmLabel = stringResource(R.string.settings_calibrate_dialog_confirm),
    validate = { text ->
      calibrationValidation(text, frozen) { error ->
        when (error) {
          CalibrationError.NotANumber -> errNotNumber
          CalibrationError.OutOfRange -> errOutOfRange
          CalibrationError.NoAppReading -> errNoReading
        }
      }
    },
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
  )
}
