package dev.pampa.pampasounds.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import dev.antigravity.fluidengine.ui.fluid.FluidAdaptiveNavigation
import dev.antigravity.fluidengine.ui.fluid.FluidAdaptiveNavigationFullScreen
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationState
import dev.antigravity.fluidengine.ui.fluid.FluidFullScreenConfirmation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHost
import dev.antigravity.fluidengine.ui.fluid.FluidScrollToTopBus
import dev.antigravity.fluidengine.ui.fluid.FluidSelectHost
import dev.antigravity.fluidengine.ui.fluid.FluidSweepHost
import dev.antigravity.fluidengine.ui.fluid.FluidTabBadge
import dev.antigravity.fluidengine.ui.fluid.FluidTabItem
import dev.antigravity.fluidengine.ui.fluid.LocalFluidBottomInset
import dev.antigravity.fluidengine.ui.fluid.LocalFluidFirstUseMemory
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidScrollToTop
import dev.antigravity.fluidengine.ui.fluid.ProvideFluidChrome
import dev.antigravity.fluidengine.ui.fluid.activity.FluidActivity
import dev.antigravity.fluidengine.ui.fluid.activity.FluidActivityHost
import dev.antigravity.fluidengine.ui.fluid.activity.FluidActivityLabels
import dev.antigravity.fluidengine.ui.fluid.activity.rememberFluidActivityHostState
import dev.antigravity.fluidengine.ui.fluid.fluidChromePages
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidGlassModalObscured
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.History
import dev.antigravity.fluidengine.ui.fluid.icons.Settings
import dev.antigravity.fluidengine.ui.fluid.icons.Speed
import dev.antigravity.fluidengine.ui.fluid.rememberFluidChromeController
import dev.antigravity.fluidengine.ui.fluid.rememberFluidConfirmationState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSelectHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSweepController
import dev.antigravity.fluidengine.ui.fluid.rememberFluidWelcomeState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.navigation.FluidNavHost
import dev.antigravity.fluidengine.ui.navigation.composable
import dev.antigravity.fluidengine.ui.navigation.rememberFluidNavController
import dev.antigravity.fluidengine.ui.page.FluidPageTransition
import dev.antigravity.fluidengine.ui.page.FluidTabPages
import dev.antigravity.fluidengine.ui.page.rememberFluidPageHostState
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.BuildConfig
import dev.pampa.pampasounds.LaunchCommand
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.audio.MeterService
import dev.pampa.pampasounds.dsp.TimeWeighting
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.history.HistoryScreen
import dev.pampa.pampasounds.ui.live.LiveScreen
import dev.pampa.pampasounds.ui.nav.Routes
import dev.pampa.pampasounds.ui.session.SessionScreen
import dev.pampa.pampasounds.ui.settings.SettingsScreen
import dev.pampa.pampasounds.ui.spectrum.SpectrumScreen
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Root-hosted full-screen confirmation overlay shared by all tabs and pushed screens. */
val LocalSoundsConfirmation = staticCompositionLocalOf<FluidConfirmationState?> { null }

enum class SoundsTab(
  val route: String,
  @get:StringRes val labelRes: Int,
  val icon: ImageVector,
  val filledIcon: ImageVector,
) {
  Live(Routes.LIVE, R.string.tab_live, FluidIcons.Speed, FluidIcons.Filled.Speed),
  Spectrum(Routes.SPECTRUM, R.string.tab_spectrum, FluidIcons.GraphicEq, FluidIcons.Filled.GraphicEq),
  History(Routes.HISTORY, R.string.tab_history, FluidIcons.History, FluidIcons.Filled.History),
  Settings(Routes.SETTINGS, R.string.tab_settings, FluidIcons.Settings, FluidIcons.Filled.Settings),
  ;

  companion object {
    fun fromRoute(route: String?): SoundsTab? = entries.firstOrNull { it.route == route }
  }
}

/**
 * Root shell on Fluid Engine 4.0 R35:
 * - Adaptive navigation (`FluidAdaptiveNavigation`: bottom glass pill on phones, rail/top pill on tablets)
 * - Kept-alive tabs (`FluidTabPages`: zero tab reconstruction, instant switch synced with glass puck)
 * - Root hosts (`FluidSelectHost`, `FluidSweepHost`, `FluidGlassModalHost`, `FluidNotificationHost`,
 *   `FluidFullScreenConfirmation`)
 * - Persistent first-use memory (`EngineFirstUseStore`) powering `rememberFluidPermission` and `FluidWelcomeSheet`
 */
@Composable
fun AppRoot(
  container: AppContainer,
  launchCommand: LaunchCommand? = null,
  launchedDirectly: Boolean = false,
  onConsumeLaunchCommand: () -> Unit = {},
) {
  val nav = rememberFluidNavController()
  val pages = rememberFluidPageHostState()
  var selectedTab by rememberSaveable { mutableStateOf(SoundsTab.Live) }

  val chromeController = rememberFluidChromeController()
  val scrollToTop = remember { FluidScrollToTopBus() }
  val activities = rememberFluidActivityHostState()
  val modalHost = rememberFluidGlassModalHostState()
  val notificationHost = rememberFluidNotificationHostState()
  val selectHost = rememberFluidSelectHostState()
  val sweepController = rememberFluidSweepController()
  val confirmationState = rememberFluidConfirmationState()
  val fallbackBackdrop = rememberGlassBackdrop()
  val backdrop = chromeController.activeBackdrop.value ?: fallbackBackdrop

  DisposableEffect(activities) {
    onDispose { activities.remove(MeterService.LIVE_ACTIVITY_ID) }
  }

  val isMeasuring by remember(container) {
    container.meterEngine.state.map { it.isMeasuring }.distinctUntilChanged()
  }.collectAsStateWithLifecycle(initialValue = false)

  val openSession = remember(nav) { { id: Long -> nav.navigate(Routes.session(id)) } }
  val openTab = remember { { target: SoundsTab -> selectedTab = target } }

  LaunchedEffect(launchCommand) {
    when (launchCommand) {
      LaunchCommand.OpenLive -> {
        nav.popBackStack(Routes.MAIN, inclusive = false)
        selectedTab = SoundsTab.Live
        onConsumeLaunchCommand()
      }
      is LaunchCommand.OpenSession -> {
        nav.popBackStack(Routes.MAIN, inclusive = false)
        selectedTab = SoundsTab.History
        nav.navigate(Routes.session(launchCommand.sessionId))
        onConsumeLaunchCommand()
      }
      null -> Unit
    }
  }

  val backStackEntry by nav.currentBackStackEntryAsState()
  val onMainRoute = backStackEntry?.destination?.route == Routes.MAIN
  val lifecycleOwner = LocalLifecycleOwner.current

  CompositionLocalProvider(
    LocalFluidFirstUseMemory provides container.firstUseStore,
    LocalFluidGlassModalHostState provides modalHost,
    LocalFluidNotificationHostState provides notificationHost,
    LocalSoundsConfirmation provides confirmationState,
  ) {
    val meter = rememberMeterController(container)
    val activityLabels = FluidActivityLabels.of(fluidLanguage())
    val locale = fluidFormatLocale()
    val pillTitleTemplate = stringResource(R.string.live_pill_title)
    val pillTitleIdle = stringResource(R.string.live_pill_title_idle)
    val showLivePill = isMeasuring && (!onMainRoute || selectedTab != SoundsTab.Live)

    // Keep the top-bar FluidActivityHost pill updated at 1 Hz (never 8 Hz), strictly while STARTED.
    LaunchedEffect(showLivePill, lifecycleOwner, container, activities, activityLabels, locale, pillTitleTemplate, pillTitleIdle) {
      if (!showLivePill) {
        activities.remove(MeterService.LIVE_ACTIVITY_ID)
        return@LaunchedEffect
      }
      lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        combine(
          container.meterEngine.state
            .map { Triple(it.isMeasuring, it.traceSeconds, it.startedAtElapsedMillis) }
            .distinctUntilChanged(),
          container.meterSettings.preferences
            .map { it.weighting to it.timeWeighting }
            .distinctUntilChanged(),
        ) { meterTuple, (weighting, timeWeighting) -> meterTuple to (weighting to timeWeighting) }
          .collect { (meterTuple, prefPair) ->
            val (measuring, _, startedElapsed) = meterTuple
            val (weighting, timeWeighting) = prefPair
            if (!measuring) {
              activities.remove(MeterService.LIVE_ACTIVITY_ID)
              return@collect
            }
            val state = container.meterEngine.state.value
            val w = weighting.ordinal
            val nowDb = state.tick?.let { tick ->
              dbfsToSpl(
                if (timeWeighting == TimeWeighting.Fast) tick.fastDb[w] else tick.slowDb[w],
                state.offsetDb,
              )
            }
            val title = if (nowDb != null && nowDb.isFinite()) {
              String.format(locale, pillTitleTemplate, "${formatDb(nowDb, locale = locale)} ${weighting.unitLabel()}")
            } else {
              pillTitleIdle
            }
            activities.publish(
              FluidActivity.recording(
                startedAtMillis = startedElapsed,
                id = MeterService.LIVE_ACTIVITY_ID,
                title = title,
                onStop = meter.stop,
                onOpen = {
                  nav.popBackStack(Routes.MAIN, inclusive = false)
                  selectedTab = SoundsTab.Live
                },
                labels = activityLabels,
              ),
            )
          }
      }
    }

    val welcome = rememberFluidWelcomeState(
      versionName = BuildConfig.VERSION_NAME.removeSuffix("-debug"),
      hasNews = true,
      hasWelcome = true,
      suppressed = launchedDirectly,
      busy = isMeasuring,
    )

    val tabItems = SoundsTab.entries.map { tab ->
      FluidTabItem(
        route = tab.route,
        label = stringResource(tab.labelRes),
        icon = tab.icon,
        filledIcon = tab.filledIcon,
        badge = if (tab == SoundsTab.Live && isMeasuring && selectedTab != SoundsTab.Live) {
          FluidTabBadge.Dot
        } else {
          null
        },
      )
    }

    FluidActivityHost(state = activities) {
      FluidSelectHost(state = selectHost, modifier = Modifier.fillMaxSize()) {
        FluidSweepHost(controller = sweepController, modifier = Modifier.fillMaxSize()) {
          Box(modifier = Modifier.fillMaxSize()) {
            ProvideFluidChrome(controller = chromeController, bottomInset = 0.dp, scrollToTop = scrollToTop) {
              Box(
                modifier = Modifier
                  .fillMaxSize()
                  .fluidChromePages()
                  .fluidGlassModalObscured(),
              ) {
                FluidAdaptiveNavigation(
                  items = tabItems,
                  selectedRoute = selectedTab.route,
                  onSelect = { item ->
                    if (!onMainRoute) nav.popBackStack(Routes.MAIN, inclusive = false)
                    SoundsTab.fromRoute(item.route)?.let(openTab)
                  },
                  onReselect = {
                    if (!onMainRoute) {
                      nav.popBackStack(Routes.MAIN, inclusive = false)
                    } else {
                      scrollToTop.request()
                    }
                  },
                  modifier = Modifier.fillMaxSize(),
                ) { insets ->
                  CompositionLocalProvider(
                    LocalFluidBottomInset provides insets.calculateBottomPadding(),
                    LocalFluidScrollToTop provides scrollToTop,
                  ) {
                    FluidNavHost(
                      navController = nav,
                      startDestination = Routes.MAIN,
                      modifier = Modifier.fillMaxSize(),
                      state = pages,
                    ) {
                      composable(Routes.MAIN) {
                        FluidTabPages(selected = selectedTab, modifier = Modifier.fillMaxSize()) { tab ->
                          when (tab) {
                            SoundsTab.Live -> LiveScreen(container, meter, openTab)
                            SoundsTab.Spectrum -> SpectrumScreen(container, meter)
                            SoundsTab.History -> HistoryScreen(container, meter, openSession)
                            SoundsTab.Settings -> SettingsScreen(container)
                          }
                        }
                      }
                      composable(
                        route = Routes.SESSION,
                        arguments = listOf(navArgument(Routes.SESSION_ID) { type = NavType.LongType }),
                        transition = FluidPageTransition.Expand,
                      ) { entry ->
                        FluidAdaptiveNavigationFullScreen {
                          SessionScreen(
                            container = container,
                            sessionId = entry.arguments?.getLong(Routes.SESSION_ID) ?: 0L,
                            onBack = { nav.popBackStack() },
                          )
                        }
                      }
                    }
                  }
                }
              }
            }

            FluidGlassModalHost(state = modalHost, backdrop = backdrop)
            FluidNotificationHost(
              state = notificationHost,
              backdrop = backdrop,
              modifier = Modifier.align(Alignment.TopCenter),
            )
            SoundsWelcomeSheet(welcome = welcome, onFinish = welcome::dismiss)
            FluidFullScreenConfirmation(
              state = confirmationState,
              sweepController = sweepController,
              backdrop = backdrop,
            )
          }
        }
      }
    }
  }
}
