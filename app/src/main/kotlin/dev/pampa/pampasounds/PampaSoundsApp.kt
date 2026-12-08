package dev.pampa.pampasounds

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.foundation.AppUpdater
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyConfig
import dev.antigravity.fluidengine.notify.FluidNotifyLabels
import dev.antigravity.fluidengine.sharein.FluidShareInFiles
import dev.antigravity.fluidengine.storage.EngineFirstUseStore
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.sync.FluidSync
import dev.antigravity.fluidengine.sync.FluidSyncHost
import dev.antigravity.fluidengine.ui.fluid.FluidUpdateController
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareFiles
import dev.pampa.pampasounds.audio.MeterEngine
import dev.pampa.pampasounds.data.CsvExporter
import dev.pampa.pampasounds.data.SessionRepository
import dev.pampa.pampasounds.data.SoundsDatabase
import dev.pampa.pampasounds.settings.MeterSettings
import dev.pampa.pampasounds.sync.SoundsSyncCoordinator
import dev.pampa.pampasounds.update.soundsUpdater
import dev.pampa.pampasounds.widget.SoundsGlanceWidget
import java.io.File
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class PampaSoundsApp : Application(), FluidSyncHost {
  val container: AppContainer by lazy { AppContainer(this) }

  override val fluidSync: FluidSync
    get() = container.syncCoordinator.engine

  override fun onCreate() {
    super.onCreate()
    FluidNotify.install(
      this,
      FluidNotifyConfig(
        smallIcon = R.drawable.ic_stat_meter,
        labels = FluidNotifyLabels.of(FluidLanguage.of(this)),
        launchActivity = MainActivity::class.java,
      ),
    )

    // Register remote account wipe handler and start encrypted session sync coordinator off Main.
    PampaAccount.onWiped(this) { container.syncCoordinator.handleRemoteWipe() }
    container.syncCoordinator.start()

    // Clean stale share exports (>24h), stale share-in temp folders, and orphaned legacy cache/exports/ off Main.
    container.appScope.launch(Dispatchers.IO) {
      FluidShareFiles.clean(this@PampaSoundsApp)
      FluidShareInFiles.clean(this@PampaSoundsApp)
      File(cacheDir, "exports").takeIf { it.exists() }?.deleteRecursively()
    }

    // Keep Glance Home widget synced with the 5 appearance fields of EngineSettings (Fluid Engine widget spec).
    container.appScope.launch {
      container.engineSettings.settings
        .map { s ->
          listOf(s.themeMode, s.accentMode, s.customAccentName, s.dynamicColorEnabled, s.amoledEnabled)
        }
        .distinctUntilChanged()
        .drop(1)
        .collect {
          runCatching { SoundsGlanceWidget().updateAll(this@PampaSoundsApp) }
        }
    }

    // Refresh Glance Home widget when measurement starts/stops, meter preferences change, or saved sessions change.
    container.appScope.launch {
      container.meterEngine.state
        .map { Triple(it.isMeasuring, it.sessionId, it.tick != null) }
        .distinctUntilChanged()
        .drop(1)
        .collect {
          runCatching { SoundsGlanceWidget().updateAll(this@PampaSoundsApp) }
        }
    }
    container.appScope.launch {
      container.meterSettings.preferences
        .map { Triple(it.weighting, it.timeWeighting, it.doseCriterion) }
        .distinctUntilChanged()
        .drop(1)
        .collect {
          runCatching { SoundsGlanceWidget().updateAll(this@PampaSoundsApp) }
        }
    }
    container.appScope.launch {
      container.sessions.observeFinished()
        .map { list -> list.firstOrNull()?.let { Triple(it.session.id, it.session.updatedAt, it.leqA) } }
        .distinctUntilChanged()
        .drop(1)
        .collect {
          runCatching { SoundsGlanceWidget().updateAll(this@PampaSoundsApp) }
        }
    }
  }
}

/**
 * Process-scoped application container holding all singletons (storage, audio engine, live activity pill, updater).
 */
class AppContainer(context: Context) {
  private val app = context.applicationContext

  /** Process-wide coroutine scope with exception handler so background/sync errors never crash the app. */
  val appScope = CoroutineScope(
    SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, throwable ->
      Log.e("PampaSoundsApp", "Uncaught coroutine failure in appScope", throwable)
    },
  )

  val engineSettings by lazy { EngineSettingsStore(app) }
  val firstUseStore by lazy { EngineFirstUseStore(app) }
  val meterSettings by lazy { MeterSettings(app) }
  private val database by lazy { SoundsDatabase.create(app) }
  val sessions by lazy { SessionRepository(database.sessions()) }
  val syncCoordinator by lazy { SoundsSyncCoordinator.create(app, sessions, appScope) }
  val csvExporter by lazy { CsvExporter(app, sessions) }
  val meterEngine by lazy { MeterEngine(app, sessions, meterSettings, appScope) }
  val updater: AppUpdater by lazy { soundsUpdater(app) }

  /** In-app update controller backed by Fluid Engine 4.0: survives tab switches and downloads cleanly. */
  val updateController: FluidUpdateController by lazy {
    FluidUpdateController(updater, appScope, currentVersion = BuildConfig.VERSION_NAME.removeSuffix("-debug"))
  }
}

val Context.container: AppContainer get() = (applicationContext as PampaSoundsApp).container
