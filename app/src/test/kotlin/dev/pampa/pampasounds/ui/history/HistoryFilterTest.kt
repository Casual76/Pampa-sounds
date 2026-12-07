package dev.pampa.pampasounds.ui.history

import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.data.SessionListItem
import dev.pampa.pampasounds.dsp.DoseCriterion
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryFilterTest {

  private val today = LocalDate.of(2026, 12, 7)

  private fun item(
    id: Long,
    name: String?,
    day: LocalDate,
    hour: Int,
    leqSpl: Double,
    durationSeconds: Double,
    doseNiosh: Double? = null,
    doseOsha: Double? = null,
    notes: String? = null,
  ): SessionListItem {
    val startedAt = day.atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    val offset = 130.0
    return SessionListItem(
      session = SessionEntity(
        id = id,
        startedAt = startedAt,
        endedAt = startedAt + (durationSeconds * 1000).toLong(),
        name = name,
        source = "Unprocessed",
        sampleRate = 48_000,
        offsetDb = offset,
        durationSeconds = durationSeconds,
        peakDbfs = null,
        doseNiosh = doseNiosh,
        doseOsha = doseOsha,
        bandsDbfs = null,
        notes = notes,
      ),
      leqA = leqSpl - offset,
      maxA = (leqSpl + 5.0) - offset,
    )
  }

  private val dataset = listOf(
    item(1, "Quiet bedroom", today, 8, leqSpl = 32.0, durationSeconds = 3600.0, doseNiosh = 0.0, doseOsha = 0.0, notes = "Windows closed"),
    item(2, "City traffic", today, 14, leqSpl = 74.0, durationSeconds = 600.0, doseNiosh = 4.0, doseOsha = 20.0, notes = null),
    item(3, null, today.minusDays(2), 21, leqSpl = 92.0, durationSeconds = 1800.0, doseNiosh = 120.0, doseOsha = 10.0, notes = "Front row"),
  )

  @Test
  fun `filters by query across name, fallback date title, and notes case-insensitively`() {
    val byName = filterAndSortSessions(dataset, "TRAFFIC", null, HistorySort.Newest, today = today, zone = ZoneOffset.UTC)
    assertEquals(listOf(2L), byName.map { it.session.id })

    val byNotes = filterAndSortSessions(dataset, "front row", null, HistorySort.Newest, today = today, zone = ZoneOffset.UTC)
    assertEquals(listOf(3L), byNotes.map { it.session.id })

    val byFallbackTitle = filterAndSortSessions(
      dataset,
      "dec 5",
      null,
      HistorySort.Newest,
      today = today,
      zone = ZoneOffset.UTC,
      fallbackTitle = { if (it.session.id == 3L) "Dec 5, 21:00" else "" },
    )
    assertEquals(listOf(3L), byFallbackTitle.map { it.session.id })
  }

  @Test
  fun `applies category chips accurately`() {
    val todayItems = filterAndSortSessions(dataset, "", HistoryFilterIds.TODAY, HistorySort.Newest, today = today, zone = ZoneOffset.UTC)
    assertEquals(listOf(2L, 1L), todayItems.map { it.session.id })

    val loudItems = filterAndSortSessions(dataset, "", HistoryFilterIds.LOUD, HistorySort.Newest, today = today, zone = ZoneOffset.UTC)
    assertEquals(listOf(2L, 3L), loudItems.map { it.session.id })

    val riskItems = filterAndSortSessions(dataset, "", HistoryFilterIds.RISK, HistorySort.Newest, today = today, zone = ZoneOffset.UTC)
    assertEquals(listOf(3L), riskItems.map { it.session.id })

    val notedItems = filterAndSortSessions(dataset, "", HistoryFilterIds.NOTES, HistorySort.Newest, today = today, zone = ZoneOffset.UTC)
    assertEquals(listOf(1L, 3L), notedItems.map { it.session.id })
  }

  @Test
  fun `sorts by newest, loudest, longest, and highest dose honoring NIOSH and OSHA criterion`() {
    assertEquals(
      listOf(2L, 1L, 3L),
      filterAndSortSessions(dataset, "", null, HistorySort.Newest, today = today, zone = ZoneOffset.UTC).map { it.session.id },
    )
    assertEquals(
      listOf(3L, 2L, 1L),
      filterAndSortSessions(dataset, "", null, HistorySort.Loudest, today = today, zone = ZoneOffset.UTC).map { it.session.id },
    )
    assertEquals(
      listOf(1L, 3L, 2L),
      filterAndSortSessions(dataset, "", null, HistorySort.Longest, today = today, zone = ZoneOffset.UTC).map { it.session.id },
    )
    assertEquals(
      listOf(3L, 2L, 1L),
      filterAndSortSessions(dataset, "", null, HistorySort.HighestDose, criterion = DoseCriterion.Niosh, today = today, zone = ZoneOffset.UTC).map { it.session.id },
    )
    assertEquals(
      listOf(2L, 3L, 1L),
      filterAndSortSessions(dataset, "", null, HistorySort.HighestDose, criterion = DoseCriterion.Osha, today = today, zone = ZoneOffset.UTC).map { it.session.id },
    )
  }
}
