package dev.pampa.pampasounds.ui.nav

/**
 * Navigation routes: a single [MAIN] destination hosting the four kept-alive tabs (`FluidTabPages`),
 * and [SESSION] pushed on top via `FluidNavHost`.
 */
object Routes {
  const val MAIN = "main"
  const val LIVE = "live"
  const val SPECTRUM = "spectrum"
  const val HISTORY = "history"
  const val SETTINGS = "settings"
  const val SESSION = "session/{id}"
  const val SESSION_ID = "id"

  fun session(id: Long): String = "session/$id"
}
