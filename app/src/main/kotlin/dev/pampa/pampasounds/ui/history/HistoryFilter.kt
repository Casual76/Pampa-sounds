package dev.pampa.pampasounds.ui.history

import dev.pampa.pampasounds.data.SessionListItem
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.ui.theme.CautionDb
import dev.pampa.pampasounds.ui.theme.DangerDb
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Filter chip IDs for History search (`FluidExpandableSearch`). */
internal object HistoryFilterIds {
  const val TODAY = "today"
  const val LOUD = "loud"
  const val RISK = "risk"
  const val NOTES = "notes"
}

/** Sorting order for saved sessions in History (`FluidSelect`). */
internal enum class HistorySort {
  Newest,
  Loudest,
  Longest,
  HighestDose,
}

/** Pure, unit-testable filtering and sorting of saved sessions. */
internal fun filterAndSortSessions(
  sessions: List<SessionListItem>,
  query: String,
  categoryId: String?,
  sort: HistorySort,
  criterion: DoseCriterion = DoseCriterion.Niosh,
  today: LocalDate = LocalDate.now(),
  zone: ZoneId = ZoneId.systemDefault(),
  fallbackTitle: (SessionListItem) -> String = { "" },
): List<SessionListItem> {
  val normalizedQuery = query.trim().lowercase()
  val filtered = sessions.filter { item ->
    val session = item.session
    val leqSpl = item.leqA?.let { dbfsToSpl(it, session.offsetDb) }?.takeUnless { it.isNaN() }
    val matchesCategory = when (categoryId) {
      HistoryFilterIds.TODAY -> Instant.ofEpochMilli(session.startedAt).atZone(zone).toLocalDate() == today
      HistoryFilterIds.LOUD -> (leqSpl ?: Double.NEGATIVE_INFINITY) >= CautionDb
      HistoryFilterIds.RISK -> (leqSpl ?: Double.NEGATIVE_INFINITY) >= DangerDb
      HistoryFilterIds.NOTES -> !session.notes.isNullOrBlank()
      else -> true
    }
    if (!matchesCategory) return@filter false
    if (normalizedQuery.isEmpty()) return@filter true
    val displayTitle = session.name ?: fallbackTitle(item)
    val nameHit = displayTitle.lowercase().contains(normalizedQuery)
    val notesHit = session.notes?.lowercase()?.contains(normalizedQuery) == true
    nameHit || notesHit
  }
  return when (sort) {
    HistorySort.Newest -> filtered.sortedByDescending { it.session.startedAt }
    HistorySort.Loudest -> filtered.sortedByDescending { item ->
      item.leqA?.let { dbfsToSpl(it, item.session.offsetDb) }?.takeUnless { it.isNaN() } ?: Double.NEGATIVE_INFINITY
    }
    HistorySort.Longest -> filtered.sortedByDescending { it.session.durationSeconds }
    HistorySort.HighestDose -> filtered.sortedByDescending { item ->
      val dose = if (criterion == DoseCriterion.Osha) item.session.doseOsha else item.session.doseNiosh
      dose ?: -1.0
    }
  }
}
