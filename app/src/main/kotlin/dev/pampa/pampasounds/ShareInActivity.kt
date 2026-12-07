package dev.pampa.pampasounds

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.sharein.FluidShareInContent
import dev.antigravity.fluidengine.sharein.FluidShareInDestination
import dev.antigravity.fluidengine.sharein.FluidShareInPolicy
import dev.antigravity.fluidengine.sharein.FluidShareInSheet
import dev.antigravity.fluidengine.sharein.FluidShareInWindow
import dev.antigravity.fluidengine.sharein.rememberFluidShareInState
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.Tune
import dev.pampa.pampasounds.audio.AudioFileAnalyzer
import dev.pampa.pampasounds.dsp.Calibration
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.theme.PampaSoundsTheme
import dev.pampa.pampasounds.widget.SoundsGlanceWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Transparent Fluid Share-In (`engine-share-in`, F8.154/F8.156) activity receiving audio or CSV
 * files from other apps (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`, `ACTION_VIEW`), analyzing the full
 * batch through `:dsp`, committing atomically in one Room transaction, and navigating to the
 * newly saved session only after the sheet closes cleanly.
 */
class ShareInActivity : ComponentActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    FluidShareInWindow.install(this)
    val appContext = applicationContext
    val container = container

    setContent {
      val initialSettings = remember { container.engineSettings.lastKnown() ?: EngineSettings() }
      val settings by container.engineSettings.settings.collectAsStateWithLifecycle(initialValue = initialSettings)
      val prefs by container.meterSettings.preferences.collectAsStateWithLifecycle(initialValue = MeterPreferences())
      var savedSessionId by rememberSaveable { mutableStateOf<Long?>(null) }

      PampaSoundsTheme(settings = settings) {
        val locale = fluidFormatLocale()
        val policy = remember { ShareInPolicy }
        val state = rememberFluidShareInState(intent = intent, policy = policy)
        val assumedOffset = Calibration.offsetDb(CaptureSource.Unprocessed, prefs.trimDb)

        val destinations = listOf(
          FluidShareInDestination(
            id = DEST_CALIBRATED,
            title = stringResource(R.string.share_in_dest_calibrated_title),
            subtitle = stringResource(
              R.string.share_in_dest_calibrated_subtitle,
              formatDb(assumedOffset, locale = locale),
            ),
            icon = FluidIcons.Tune,
          ),
          FluidShareInDestination(
            id = DEST_RAW,
            title = stringResource(R.string.share_in_dest_raw_title),
            subtitle = stringResource(R.string.share_in_dest_raw_subtitle),
            icon = FluidIcons.GraphicEq,
          ),
        )

        FluidShareInSheet(
          state = state,
          destinations = destinations,
          title = stringResource(R.string.app_name),
          editableName = true,
          showRetry = true,
          onSave = { destination, content ->
            // Analyze entire batch and commit atomically; keep post-save navigation decoupled from onSave.
            savedSessionId = importAndAnalyzeBatch(appContext, destination.id, content)
          },
          onClose = {
            savedSessionId?.let { id ->
              runCatching { openAnalyzedSession(appContext, id) }
            }
            finish()
          },
        )
      }
    }
  }

  private companion object {
    const val DEST_CALIBRATED = "calibrated"
    const val DEST_RAW = "raw_dbfs"

    val ShareInPolicy = FluidShareInPolicy(
      acceptedTypes = listOf(
        "audio/*",
        "text/csv",
        "text/comma-separated-values",
        "application/csv",
      ),
      maxFileBytes = 100L * 1024 * 1024,
      maxTotalBytes = 250L * 1024 * 1024,
      maxFiles = 5,
      acceptText = false,
    )

    suspend fun importAndAnalyzeBatch(
      appContext: Context,
      destinationId: String,
      content: FluidShareInContent,
    ): Long = withContext(Dispatchers.Default) {
      val container = (appContext as PampaSoundsApp).container
      val prefs = container.meterSettings.preferences.first()
      val isCalibrated = destinationId == DEST_CALIBRATED
      val offsetDb = if (isCalibrated) {
        Calibration.offsetDb(CaptureSource.Unprocessed, prefs.trimDb)
      } else {
        0.0
      }

      if (content.files.isEmpty()) {
        throw IllegalArgumentException(appContext.getString(R.string.share_in_error_unsupported))
      }

      val coroutineCtx = currentCoroutineContext()
      val now = System.currentTimeMillis()
      val analyzedBatch = content.files.mapIndexed { idx, file ->
        coroutineCtx.ensureActive()
        val displayName = content.nameOf(file)
        val analyzed = AudioFileAnalyzer.analyzeFile(
          file = file,
          displayName = displayName,
          offsetDb = offsetDb,
          computeDose = isCalibrated,
          startedAt = now + idx,
          ensureActive = { coroutineCtx.ensureActive() },
        )
        Triple(analyzed.session, analyzed.stats, analyzed.samples)
      }

      val savedIds = container.sessions.saveImportedBatch(analyzedBatch)
      runCatching { SoundsGlanceWidget().updateAll(appContext) }
      savedIds.last()
    }

    fun openAnalyzedSession(appContext: Context, sessionId: Long) {
      val intent = Intent(appContext, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        putExtra(MainActivity.EXTRA_OPEN_SESSION_ID, sessionId)
      }
      appContext.startActivity(intent)
    }
  }
}
