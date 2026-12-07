package dev.pampa.pampasounds.ui.nav

import dev.pampa.pampasounds.ui.SoundsTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SoundsNavigationTest {

  @Test
  fun `Routes builds session path cleanly`() {
    assertEquals("session/42", Routes.session(42L))
  }

  @Test
  fun `SoundsTab routes are unique and round-trip via fromRoute`() {
    val routes = SoundsTab.entries.map { it.route }.toSet()
    assertEquals(SoundsTab.entries.size, routes.size)
    for (tab in SoundsTab.entries) {
      assertEquals(tab, SoundsTab.fromRoute(tab.route))
    }
    assertNull(SoundsTab.fromRoute("unknown"))
    assertNull(SoundsTab.fromRoute(null))
  }
}
