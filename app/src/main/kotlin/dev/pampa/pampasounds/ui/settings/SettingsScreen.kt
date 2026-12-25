package dev.pampa.pampasounds.ui.settings

import android.content.ComponentName
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.ui.PampaAccountAction
import dev.antigravity.fluidengine.account.ui.PampaAccountRow
import dev.antigravity.fluidengine.account.ui.openPampaAccountAction
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.SyncState
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAlertInitialFocus
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationPreset
import dev.antigravity.fluidengine.ui.fluid.FluidEngineLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroup
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupItem
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupSeparator
import dev.antigravity.fluidengine.ui.fluid.FluidGlassPreference
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSize
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabsSize
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidInputErrorPill
import dev.antigravity.fluidengine.ui.fluid.FluidLicense
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidRowValue
import dev.antigravity.fluidengine.ui.fluid.FluidRulerDial
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSelect
import dev.antigravity.fluidengine.ui.fluid.FluidSelectOption
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.fluidAppearanceSection
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidLicensesSection
import dev.antigravity.fluidengine.ui.fluid.fluidUpdateSection
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidSyncIndicator
import dev.antigravity.fluidengine.widget.FluidQuickTileCard
import dev.antigravity.fluidengine.widget.FluidQuickTileOffer
import dev.antigravity.fluidengine.widget.FluidWidgetEntry
import dev.antigravity.fluidengine.widget.FluidWidgetPreview
import dev.antigravity.fluidengine.widget.FluidWidgetShowcase
import dev.antigravity.fluidengine.widget.FluidWidgetSize
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.BuildConfig
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.dsp.Calibration
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.TimeWeighting
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.sync.SyncAvailability
import dev.pampa.pampasounds.tile.MeterTileService
import dev.pampa.pampasounds.ui.LocalSoundsConfirmation
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatSessionStart
import dev.pampa.pampasounds.ui.format.labelRes
import dev.pampa.pampasounds.ui.format.shortLabel
import dev.pampa.pampasounds.ui.theme.PampaSoundsBrand
import dev.pampa.pampasounds.widget.SoundsWidgetContent
import dev.pampa.pampasounds.widget.SoundsWidgetReceiver
import dev.pampa.pampasounds.widget.SoundsWidgetSnapshot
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
  val confirmation = LocalSoundsConfirmation.current
  var calibrating by rememberSaveable { mutableStateOf(false) }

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
  val trimZeroLabel = stringResource(R.string.settings_trim_zero)
  val trimDirectionLabel = when {
    trim == 0.0 -> trimZeroLabel
    trim > 0 -> stringResource(R.string.settings_trim_higher)
    else -> stringResource(R.string.settings_trim_lower)
  }
  val calibrationSavedLabel = stringResource(R.string.settings_calibration_saved)
  val doseOptions = listOf(
    FluidSelectOption(DoseCriterion.Niosh, stringResource(R.string.settings_dose_niosh_option)),
    FluidSelectOption(DoseCriterion.Osha, stringResource(R.string.settings_dose_osha_option)),
  )
  val context = LocalContext.current
  val appContext = remember(context) { context.applicationContext }
  val accountState by remember(appContext) { PampaAccount.state(appContext) }.collectAsStateWithLifecycle()
  val showAccount by remember(appContext) { PampaAccount.accountVisible(appContext) }.collectAsStateWithLifecycle()
  val syncStatus by container.syncCoordinator.syncStatus.collectAsStateWithLifecycle()
  val syncAvailability by container.syncCoordinator.availability.collectAsStateWithLifecycle()
  val language = fluidLanguage()
  val isEnglish = fluidLanguage() == dev.antigravity.fluidengine.foundation.FluidLanguage.English
  val roleBouncyCastle = stringResource(R.string.license_role_bouncycastle)
  val roleAndroidX = stringResource(R.string.license_role_androidx)
  val roleProtobuf = stringResource(R.string.license_role_protobuf)
  val roleKotlinx = stringResource(R.string.license_role_kotlinx)
  val allLicenses = remember(isEnglish, roleBouncyCastle, roleAndroidX, roleProtobuf, roleKotlinx) {
    val engineLicenses = if (isEnglish) {
      FluidEngineLicenses.map { entry ->
        val englishRole = when (entry.name) {
          "AndroidLiquidGlass (backdrop)" -> "Liquid glass surfaces: backdrop capture, refractive lens, specular rim, and thickness."
          "LibrePods" -> "Interactive glass buttons, haptics, and finger-following page transitions."
          "Material Symbols" -> "Rounded 500-weight vector icons bundled in FluidIcons."
          "Haze" -> "Two-pass progressive edge blur for FluidScrollEdge."
          "ThumbHash" -> "Compact placeholder image hashes decoded by FluidAsyncImage."
          "Inter" -> "Interface typography family across the entire app."
          "Square" -> "Design inspiration for refractive glass rendering on Android."
          else -> entry.role
        }
        entry.copy(role = englishRole)
      }
    } else {
      FluidEngineLicenses
    }
    engineLicenses + listOf(
      FluidLicense(
        name = "Bouncy Castle",
        author = "Legion of the Bouncy Castle Inc.",
        licence = "MIT License",
        url = "https://www.bouncycastle.org/",
        role = roleBouncyCastle,
      ),
      FluidLicense(
        name = "AndroidX Jetpack (Room, Glance, WorkManager)",
        author = "Google LLC",
        licence = "Apache License 2.0",
        url = "https://developer.android.com/jetpack",
        role = roleAndroidX,
      ),
      // DataStore 1.1.7 ships its own repackaged protobuf runtime, under a different licence than AndroidX.
      FluidLicense(
        name = "Protocol Buffers",
        author = "Google LLC",
        licence = "BSD 3-Clause License",
        url = "https://github.com/protocolbuffers/protobuf",
        role = roleProtobuf,
        maven = "androidx.datastore:datastore-preferences-external-protobuf",
      ),
      FluidLicense(
        name = "Kotlinx Coroutines & Serialization",
        author = "JetBrains s.r.o.",
        licence = "Apache License 2.0",
        url = "https://github.com/Kotlin",
        role = roleKotlinx,
      ),
    )
  }

  val appName = stringResource(R.string.app_name)
  val widgetTitle = stringResource(R.string.widget_sounds_title)
  val widgetDescription = stringResource(R.string.widget_sounds_description)
  val widgetSample = remember(appContext, language) { SoundsWidgetSnapshot.sample(appContext) }
  val widgetEntries = remember(appContext, widgetTitle, widgetDescription, widgetSample, engineSettings, language) {
    listOf(
      FluidWidgetEntry(
        provider = ComponentName(appContext, SoundsWidgetReceiver::class.java),
        title = widgetTitle,
        description = widgetDescription,
        preview = FluidWidgetPreview.Glance {
          SoundsWidgetContent(
            context = appContext,
            snapshot = widgetSample,
            settings = engineSettings,
          )
        },
        sizes = FluidWidgetSize.all(language),
      ),
    )
  }
  val tileLabel = stringResource(R.string.tile_meter_label)
  val tileDescription = stringResource(R.string.tile_meter_description)
  val tileOffer = remember(appContext, tileLabel, tileDescription) {
    FluidQuickTileOffer(
      service = ComponentName(appContext, MeterTileService::class.java),
      label = tileLabel,
      description = tileDescription,
      icon = R.drawable.ic_stat_meter,
    )
  }

  FluidScreen(
    title = stringResource(R.string.settings_title),
    subtitle = stringResource(R.string.settings_subtitle),
    ambient = remember { FluidAmbient(tone = FluidHeroTone.Tertiary) },
    toolbar = { title() },
  ) {
    // The row hides itself while the account is closed to the public: its title and frame go with it.
    if (showAccount) {
      item(key = "account-header") {
        FluidSectionHeader(title = stringResource(R.string.settings_section_account))
      }
      item(key = "account") {
        FluidListGroup(glass = true) {
          PampaAccountRow()
          if (accountState is AccountState.SignedIn) {
            FluidListDivider()
            when (syncAvailability) {
              SyncAvailability.Ready -> {
                val lastSyncAt = syncStatus.lastSuccessfulSyncEpochMillis
                val syncSubtitle = when {
                  syncStatus.state == SyncState.SYNCING -> stringResource(R.string.settings_sync_syncing)
                  !syncStatus.message.isNullOrBlank() -> syncStatus.message!!
                  syncStatus.pending > 0 -> pluralStringResource(R.plurals.settings_sync_pending, syncStatus.pending, syncStatus.pending)
                  lastSyncAt != null -> stringResource(R.string.settings_sync_last, formatSessionStart(lastSyncAt))
                  else -> stringResource(R.string.settings_sync_ready)
                }
                FluidListRow(
                  title = stringResource(R.string.settings_sync_title),
                  subtitle = syncSubtitle,
                  badge = { FluidSyncIndicator(syncStatus) },
                  onClick = { scope.launch { container.syncCoordinator.syncNow() } },
                  disclosure = false,
                )
              }
              SyncAvailability.Locked, SyncAvailability.NeedsDoor, SyncAvailability.NoE2e -> {
                val reason = when (syncAvailability) {
                  SyncAvailability.Locked -> stringResource(R.string.settings_sync_locked)
                  SyncAvailability.NeedsDoor -> stringResource(R.string.settings_sync_needs_door)
                  else -> stringResource(R.string.settings_sync_no_e2e)
                }
                FluidListRow(
                  title = stringResource(R.string.settings_sync_title),
                  subtitle = reason,
                  onClick = { openPampaAccountAction(context, PampaAccountAction.OPEN_ACCOUNT) },
                )
              }
              SyncAvailability.NotEnabledYet -> {
                FluidListRow(
                  title = stringResource(R.string.settings_sync_title),
                  subtitle = stringResource(R.string.settings_sync_not_enabled),
                  onClick = { scope.launch { container.syncCoordinator.syncNow() } },
                  disclosure = false,
                )
              }
              SyncAvailability.SignedOut -> Unit
            }
          }
        }
      }
    }

    item(key = "calibration-header") {
      FluidSectionHeader(
        title = stringResource(R.string.settings_section_calibration),
        detail = stringResource(R.string.settings_section_calibration_detail),
      )
    }
    item(key = "calibration") {
      FluidCard(glass = true) {
        Column(
          modifier = Modifier.fillMaxWidth(),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          FluidRulerDial(
            value = { (draftTrim ?: prefs.trimDb.toFloat()).coerceIn(-trimRange, trimRange) },
            onValueChange = { draftTrim = (it * 10f).roundToInt() / 10f },
            valueRange = -trimRange..trimRange,
            step = 0.1f,
            majorEvery = 10,
            neutralValue = 0f,
            valueText = { v -> "${if (v > 0f) "+" else ""}${formatDb(v.toDouble(), locale = locale)} dB" },
            contentDescription = stringResource(R.string.settings_trim_slider_cd),
            onValueChangeFinished = {
              val value = draftTrim ?: return@FluidRulerDial
              scope.launch {
                container.meterSettings.setTrim(value.toDouble())
                draftTrim = null
              }
            },
            modifier = Modifier.fillMaxWidth(),
          )

          Text(
            text = trimDirectionLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
          )

          Text(
            text = stringResource(R.string.settings_dial_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
          )

          FluidGlassButtonGroup(
            size = FluidGlassSize.Compact,
            label = stringResource(R.string.settings_trim_slider_cd),
          ) {
            val steps = listOf(-1.0, -0.1, 0.1, 1.0)
            steps.forEachIndexed { index, step ->
              if (index > 0) FluidGlassButtonGroupSeparator()
              FluidGlassButtonGroupItem(
                text = (if (step > 0) "+" else "−") + formatDb(abs(step), locale = locale),
                grip = FluidPressGrip.YieldsToScroll,
                onClick = { scope.launch { container.meterSettings.setTrim(prefs.trimDb + step) } },
              )
            }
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
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            stringResource(R.string.settings_weighting_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
          FluidGlassTabs(
            options = FrequencyWeighting.entries,
            selected = prefs.weighting,
            onSelect = { scope.launch { container.meterSettings.setWeighting(it) } },
            size = FluidGlassTabsSize.Regular,
            label = { "dB(${it.shortLabel()})" },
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
          FluidGlassTabs(
            options = TimeWeighting.entries,
            selected = prefs.timeWeighting,
            onSelect = { scope.launch { container.meterSettings.setTimeWeighting(it) } },
            size = FluidGlassTabsSize.Compact,
            label = { if (it == TimeWeighting.Fast) fastLabel else slowLabel },
          )
          Text(
            stringResource(R.string.settings_time_weighting_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )

          FluidSelect(
            options = doseOptions,
            selected = prefs.doseCriterion,
            onSelect = { scope.launch { container.meterSettings.setDoseCriterion(it) } },
            label = stringResource(R.string.settings_dose_criterion_title),
            modifier = Modifier.fillMaxWidth(),
          )
          Text(
            stringResource(R.string.settings_dose_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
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

    item(key = "widget-header") { FluidSectionHeader(title = stringResource(R.string.settings_section_widget)) }
    item(key = "widget-showcase") {
      FluidWidgetShowcase(
        entries = widgetEntries,
        appName = appName,
        modifier = Modifier.fillMaxWidth(),
      )
    }

    // Quick Settings Tile belongs in its own Settings section, never inside FluidWidgetShowcase (F8.25b).
    item(key = "quick-tile-header") { FluidSectionHeader(title = stringResource(R.string.settings_section_quick_tile)) }
    item(key = "quick-tile") {
      FluidQuickTileCard(
        offer = tileOffer,
        modifier = Modifier.fillMaxWidth(),
      )
    }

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
    fluidLicensesSection(licences = allLicenses, glass = true)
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
        val newTrim = Calibration.trimForReference(prefs.trimDb, measured, reference)
        scope.launch {
          container.meterSettings.setTrim(newTrim)
          confirmation?.show(
            title = calibrationSavedLabel,
            subtitle = "${if (newTrim > 0) "+" else ""}${formatDb(newTrim, locale = locale)} dB",
            preset = FluidConfirmationPreset.Verified,
            sweepOrigin = null,
          )
        }
      },
    )
  }
}

/**
 * Reference-meter calibration dialog with R35 `FluidTextField` + `FluidInputErrorPill`:
 * freezes the app's reading when opened so the comparison against a reference meter is calm and exact.
 * Shows validation errors only after a confirm attempt or IME Done so typing multi-digit values never flashes errors.
 */
@Composable
internal fun CalibrationDialog(
  currentReading: Double?,
  unit: String,
  onDismiss: () -> Unit,
  onConfirm: (measured: Double, reference: Double) -> Unit,
) {
  val frozenRaw = rememberSaveable { currentReading ?: Double.NaN }
  val frozen = frozenRaw.takeUnless { it.isNaN() }
  val locale = fluidFormatLocale()
  var input by rememberSaveable { mutableStateOf("") }
  var errorTrigger by rememberSaveable { mutableIntStateOf(0) }

  val errNotNumber = stringResource(R.string.calibration_error_not_number)
  val errOutOfRange = stringResource(R.string.calibration_error_out_of_range)
  val errNoReading = stringResource(R.string.calibration_error_no_reading)

  val verdict = validateCalibrationInput(input, frozen)
  val errorMessage = when (verdict) {
    is CalibrationVerdict.Invalid -> when (verdict.error) {
      CalibrationError.NotANumber -> errNotNumber
      CalibrationError.OutOfRange -> errOutOfRange
      CalibrationError.NoAppReading -> errNoReading
    }
    else -> null
  }
  val showError = errorTrigger > 0 && errorMessage != null

  fun submit() {
    if (verdict == CalibrationVerdict.Valid) {
      val reference = parseReference(input)
      if (frozen != null && reference != null) onConfirm(frozen, reference)
    } else if (verdict is CalibrationVerdict.Invalid) {
      errorTrigger++
    }
  }

  FluidAlert(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.settings_calibrate_dialog_title),
    message = stringResource(R.string.settings_calibrate_dialog_message, unit, formatDb(frozen, locale = locale)),
    actions = listOf(
      FluidAlertAction(stringResource(R.string.action_cancel), onClick = onDismiss),
      FluidAlertAction(
        stringResource(R.string.settings_calibrate_dialog_confirm),
        emphasis = FluidAlertAction.Emphasis.Preferred,
        enabled = verdict != CalibrationVerdict.Incomplete,
        onClick = ::submit,
      ),
    ),
    initialFocus = FluidAlertInitialFocus.FirstControl,
  ) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      FluidTextField(
        value = input,
        onValueChange = {
          input = it
          if (errorTrigger > 0) errorTrigger = 0
        },
        placeholder = stringResource(R.string.settings_calibrate_dialog_placeholder),
        isError = showError,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        modifier = Modifier.fillMaxWidth(),
      )
      FluidInputErrorPill(
        message = errorMessage,
        visible = showError,
        trigger = errorTrigger,
      )
    }
  }
}
