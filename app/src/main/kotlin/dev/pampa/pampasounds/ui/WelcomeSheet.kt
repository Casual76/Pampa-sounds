package dev.pampa.pampasounds.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.foundation.FluidWelcomeKind
import dev.antigravity.fluidengine.ui.fluid.FluidWelcomeFeature
import dev.antigravity.fluidengine.ui.fluid.FluidWelcomePage
import dev.antigravity.fluidengine.ui.fluid.FluidWelcomeSheet
import dev.antigravity.fluidengine.ui.fluid.FluidWelcomeState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidFirstUseLabels
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.History
import dev.antigravity.fluidengine.ui.fluid.icons.Language
import dev.antigravity.fluidengine.ui.fluid.icons.Layers
import dev.antigravity.fluidengine.ui.fluid.icons.Palette
import dev.antigravity.fluidengine.ui.fluid.icons.Speed
import dev.antigravity.fluidengine.ui.fluid.icons.Tune
import dev.pampa.pampasounds.R

/**
 * The version the news in [SoundsWelcomeSheet] are about, not the version of the app: a corrective release must not show
 * them again to those who have already read them. Change it together with the news.
 */
internal const val WHATS_NEW_VERSION = "1.2.0"

@Composable
internal fun SoundsWelcomeSheet(
  welcome: FluidWelcomeState,
  onFinish: () -> Unit,
) {
  val kind = welcome.kind ?: return
  val labels = LocalFluidFirstUseLabels.current
  val appName = stringResource(R.string.app_name)
  val pages = when (kind) {
    FluidWelcomeKind.Welcome -> listOf(
      FluidWelcomePage(
        title = labels.welcomeTitle(appName),
        icon = FluidIcons.Speed,
        features = listOf(
          FluidWelcomeFeature(
            icon = FluidIcons.Speed,
            title = stringResource(R.string.welcome_feature_meter_title),
            text = stringResource(R.string.welcome_feature_meter_text),
          ),
          FluidWelcomeFeature(
            icon = FluidIcons.GraphicEq,
            title = stringResource(R.string.welcome_feature_spectrum_title),
            text = stringResource(R.string.welcome_feature_spectrum_text),
          ),
          FluidWelcomeFeature(
            icon = FluidIcons.History,
            title = stringResource(R.string.welcome_feature_history_title),
            text = stringResource(R.string.welcome_feature_history_text),
          ),
          FluidWelcomeFeature(
            icon = FluidIcons.Tune,
            title = stringResource(R.string.welcome_feature_calibration_title),
            text = stringResource(R.string.welcome_feature_calibration_text),
          ),
        ),
      ),
    )
    FluidWelcomeKind.WhatsNew -> listOf(
      FluidWelcomePage(
        title = labels.whatsNewTitle(appName),
        icon = FluidIcons.AutoAwesome,
        features = listOf(
          FluidWelcomeFeature(
            icon = FluidIcons.AutoAwesome,
            title = stringResource(R.string.whats_new_glass_title),
            text = stringResource(R.string.whats_new_glass_text),
          ),
          FluidWelcomeFeature(
            icon = FluidIcons.Layers,
            title = stringResource(R.string.whats_new_tabs_title),
            text = stringResource(R.string.whats_new_tabs_text),
          ),
          FluidWelcomeFeature(
            icon = FluidIcons.Language,
            title = stringResource(R.string.whats_new_i18n_title),
            text = stringResource(R.string.whats_new_i18n_text),
          ),
          FluidWelcomeFeature(
            icon = FluidIcons.Palette,
            title = stringResource(R.string.whats_new_appearance_title),
            text = stringResource(R.string.whats_new_appearance_text),
          ),
        ),
      ),
    )
  }

  FluidWelcomeSheet(
    visible = welcome.isShowing,
    onFinish = onFinish,
    pages = pages,
    privacyNote = stringResource(R.string.welcome_privacy_note),
  )
}
