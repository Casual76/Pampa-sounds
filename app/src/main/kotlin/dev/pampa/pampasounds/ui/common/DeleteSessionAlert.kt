package dev.pampa.pampasounds.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.pampa.pampasounds.R

/**
 * Confirmation alert before deleting a session, shared by History and Session detail.
 */
@Composable
fun DeleteSessionAlert(
  message: String,
  onDismiss: () -> Unit,
  onConfirm: () -> Unit,
) {
  FluidAlert(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.delete_session_title),
    message = message,
    actions = listOf(
      FluidAlertAction(stringResource(R.string.action_cancel), onClick = onDismiss),
      FluidAlertAction(
        stringResource(R.string.action_delete),
        onClick = onConfirm,
        emphasis = FluidAlertAction.Emphasis.Destructive,
      ),
    ),
  )
}
