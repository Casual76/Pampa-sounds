package dev.pampa.pampasounds.ui.history

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.revisions.FluidVersionChoiceSheet
import dev.antigravity.fluidengine.sync.SyncResolution
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidExpandableSearch
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabsSize
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidListDetailScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidListDetailSizes
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSearchCategory
import dev.antigravity.fluidengine.ui.fluid.FluidSearchResultItem
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSelect
import dev.antigravity.fluidengine.ui.fluid.FluidSelectOption
import dev.antigravity.fluidengine.ui.fluid.FluidSelectionMark
import dev.antigravity.fluidengine.ui.fluid.FluidSelectionMode
import dev.antigravity.fluidengine.ui.fluid.FluidSelectionState
import dev.antigravity.fluidengine.ui.fluid.FluidSwipeAction
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.asContextAction
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidGlassGroups
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidPermissionSource
import dev.antigravity.fluidengine.ui.fluid.fluidSwipeActions
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSwipeState
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidButtonRole
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidSelectionLabels
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.selectButton
import dev.antigravity.fluidengine.ui.fluid.toolbar.selection
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.antigravity.fluidengine.ui.theme.LocalFluidRouteFront
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.data.SessionListItem
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.sync.SyncAvailability
import dev.pampa.pampasounds.ui.MeterController
import dev.pampa.pampasounds.ui.charts.LevelLineChart
import dev.pampa.pampasounds.ui.charts.TimeLabel
import dev.pampa.pampasounds.ui.common.DeleteSessionAlert
import dev.pampa.pampasounds.ui.format.formatDayTitle
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatDurationWords
import dev.pampa.pampasounds.ui.format.formatHourMinute
import dev.pampa.pampasounds.ui.format.formatPercent
import dev.pampa.pampasounds.ui.format.formatSessionStart
import dev.pampa.pampasounds.ui.format.isRawDbfsSession
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.session.SessionScreen
import dev.pampa.pampasounds.ui.theme.rememberLevelPalette
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Time window shown for the active/last measurement trace. */
enum class TraceRange(@get:StringRes val labelRes: Int, val seconds: Int?) {
  Minute(R.string.history_trace_range_1m, 60),
  FiveMinutes(R.string.history_trace_range_5m, 300),
  Quarter(R.string.history_trace_range_15m, 900),
  Hour(R.string.history_trace_range_1h, 3600),
  All(R.string.history_trace_range_all, null),
}

@Immutable
private data class HistoryMeterSlice(
  val isMeasuring: Boolean = false,
  val sessionId: Long? = null,
  val startedAt: Long = 0L,
  val offsetDb: Double = 0.0,
  val traceSeconds: Int = 0,
)

/**
 * History tab on Fluid Engine 4.0 R35:
 * - Adaptive list-detail (`FluidListDetailScaffold`: full list on phones, side-by-side list + detail on wide tablets)
 * - `FluidGlassTabs` for live trace range
 * - `FluidExpandableSearch` with animated category filter chips + GOOEY `FluidSelect` sort order
 * - Declared multi-select `toolbar { selection(...) }` with `FluidCheckbox` and bulk delete
 * - `fluidSwipeActions` mirrored into long-press `contextActions` via `asContextAction()`
 */
@Composable
fun HistoryScreen(
  container: AppContainer,
  meter: MeterController,
  onOpenSession: (Long) -> Unit,
) {
  var selectedDetailId by rememberSaveable { mutableStateOf<Long?>(null) }
  val ambient = remember { FluidAmbient(tone = FluidHeroTone.SecondaryToTertiary) }
  val sizes = remember { FluidListDetailSizes(listMin = 340.dp, listMax = 460.dp, detailMin = 440.dp) }

  FluidListDetailScaffold(
    ambient = ambient,
    showDetail = selectedDetailId != null,
    sizes = sizes,
    list = { twoPane ->
      // When rotating from tablet two-pane to compact single-pane, promote the open session to a pushed route.
      LaunchedEffect(twoPane) {
        if (!twoPane) {
          selectedDetailId?.let { id ->
            selectedDetailId = null
            onOpenSession(id)
          }
        }
      }
      HistoryListPane(
        container = container,
        meter = meter,
        ambient = ambient,
        selectedDetailId = if (twoPane) selectedDetailId else null,
        onOpenSession = { id ->
          if (twoPane) selectedDetailId = id else onOpenSession(id)
        },
        onSessionDeleted = { deletedIds ->
          if (selectedDetailId != null && selectedDetailId in deletedIds) {
            selectedDetailId = null
          }
        },
      )
    },
    detail = {
      val id = selectedDetailId
      if (id != null) {
        SessionScreen(
          container = container,
          sessionId = id,
          onBack = { selectedDetailId = null },
        )
      } else {
        FluidScreen(
          title = stringResource(R.string.session_default_title),
          ambient = ambient,
          toolbar = { title() },
        ) {
          item(key = "detail-placeholder") {
            FluidCard(glass = true) {
              FluidEmptyState(
                title = stringResource(R.string.history_detail_empty_title),
                detail = stringResource(R.string.history_detail_empty_detail),
              )
            }
          }
        }
      }
    },
  )
}

@Composable
private fun HistoryListPane(
  container: AppContainer,
  meter: MeterController,
  ambient: FluidAmbient,
  selectedDetailId: Long?,
  onOpenSession: (Long) -> Unit,
  onSessionDeleted: (Set<Long>) -> Unit,
) {
  val engine = container.meterEngine
  val isFront by LocalFluidRouteFront.current
  val locale = fluidFormatLocale()
  val selectionLabels = FluidSelectionLabels.of(fluidLanguage())

  // Only collect 1 Hz trace updates while History is visible and STARTED; offscreen tabs do zero snapshot copies.
  val slice = if (isFront) {
    remember(engine) {
      engine.state.map {
        HistoryMeterSlice(
          isMeasuring = it.isMeasuring,
          sessionId = it.sessionId,
          startedAt = it.startedAt,
          offsetDb = it.offsetDb,
          traceSeconds = it.traceSeconds,
        )
      }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(
      initialValue = engine.state.value.let {
        HistoryMeterSlice(it.isMeasuring, it.sessionId, it.startedAt, it.offsetDb, it.traceSeconds)
      },
    ).value
  } else {
    val s = engine.state.value
    HistoryMeterSlice(s.isMeasuring, s.sessionId, s.startedAt, s.offsetDb, s.traceSeconds)
  }

  val prefs by container.meterSettings.preferences.collectAsStateWithLifecycle(initialValue = MeterPreferences())
  val sessions by container.sessions.observeFinished().collectAsStateWithLifecycle(initialValue = null)
  val syncStatus by container.syncCoordinator.syncStatus.collectAsStateWithLifecycle()
  val syncAvailability by container.syncCoordinator.availability.collectAsStateWithLifecycle()
  val conflicts by container.syncCoordinator.conflicts.collectAsStateWithLifecycle()
  val notifications = LocalFluidNotificationHostState.current
  val palette = rememberLevelPalette()
  val scope = rememberCoroutineScope()

  var range by rememberSaveable { mutableStateOf(TraceRange.FiveMinutes) }
  var query by rememberSaveable { mutableStateOf("") }
  var selectedFilter by rememberSaveable { mutableStateOf<String?>(null) }
  var sortOrder by rememberSaveable { mutableStateOf(HistorySort.Newest) }
  var selecting by rememberSaveable { mutableStateOf(false) }
  var selectionState by rememberSaveable(stateSaver = FluidSelectionState.saver<Long>()) {
    mutableStateOf(FluidSelectionState<Long>())
  }
  var pendingDeleteId by rememberSaveable { mutableStateOf<Long?>(null) }
  var pendingBulkIds by rememberSaveable { mutableStateOf<LongArray?>(null) }
  var activeConflictKey by rememberSaveable { mutableStateOf<String?>(null) }

  val todayTitle = stringResource(R.string.date_today_title)
  val yesterdayTitle = stringResource(R.string.date_yesterday_title)
  val todayShort = stringResource(R.string.date_today)
  val yesterdayShort = stringResource(R.string.date_yesterday)
  val deleteLabel = stringResource(R.string.action_delete)
  val rangeLabels = TraceRange.entries.associateWith { stringResource(it.labelRes) }
  val today = LocalDate.now()

  val filteredSessions = remember(sessions, query, selectedFilter, sortOrder, prefs.doseCriterion, today, locale, todayShort, yesterdayShort) {
    sessions?.let {
      filterAndSortSessions(
        sessions = it,
        query = query,
        categoryId = selectedFilter,
        sort = sortOrder,
        criterion = prefs.doseCriterion,
        today = today,
        fallbackTitle = { entry ->
          formatSessionStart(entry.session.startedAt, todayShort, yesterdayShort, today = today, locale = locale)
        },
      )
    }
  }

  val trace = remember(isFront, slice.traceSeconds, prefs.weighting, slice.sessionId) {
    if (isFront) engine.trace.snapshot(prefs.weighting) else null
  }

  val categories = listOf(
    FluidSearchCategory(HistoryFilterIds.TODAY, stringResource(R.string.history_filter_today)),
    FluidSearchCategory(HistoryFilterIds.LOUD, stringResource(R.string.history_filter_loud)),
    FluidSearchCategory(HistoryFilterIds.RISK, stringResource(R.string.history_filter_risk)),
    FluidSearchCategory(HistoryFilterIds.NOTES, stringResource(R.string.history_filter_notes)),
  )

  val sortOptions = listOf(
    FluidSelectOption(HistorySort.Newest, stringResource(R.string.history_sort_newest)),
    FluidSelectOption(HistorySort.Loudest, stringResource(R.string.history_sort_loudest)),
    FluidSelectOption(HistorySort.Longest, stringResource(R.string.history_sort_longest)),
    FluidSelectOption(HistorySort.HighestDose, stringResource(R.string.history_sort_dose)),
  )

  val visibleIds = remember(filteredSessions) { filteredSessions?.mapTo(linkedSetOf()) { it.session.id }.orEmpty() }
  val selectedIds = remember(selectionState.mode, visibleIds) {
    visibleIds.filterTo(linkedSetOf()) { selectionState.isSelected(it) }
  }
  val allSelected = selectedIds.isNotEmpty() && selectedIds.size == visibleIds.size
  val pendingBulk = remember(pendingBulkIds) { pendingBulkIds?.toSet() }

  // Wait for Room after restoration. Hidden or removed rows must not rejoin a later selection.
  LaunchedEffect(visibleIds, sessions?.isEmpty()) {
    val loaded = sessions ?: return@LaunchedEffect
    selectionState.retainOnly(visibleIds)
    if (loaded.isEmpty()) selecting = false
    pendingDeleteId = pendingDeleteId?.takeIf { it in visibleIds }
    if (pendingBulk != selectedIds) pendingBulkIds = null
  }

  val subtitle = sessions?.let { list ->
    if (list.isEmpty()) stringResource(R.string.history_subtitle_empty)
    else pluralStringResource(R.plurals.history_subtitle_count, list.size, list.size)
  }

  val dangerColor = MaterialTheme.colorScheme.error

  FluidScreen(
    title = stringResource(R.string.history_title),
    subtitle = subtitle,
    ambient = ambient,
    toolbar = {
      if (selecting) {
        selection(
          state = selectionState,
          count = selectedIds.size,
          onSelectAll = if (visibleIds.isEmpty()) null else ({
            if (allSelected) selectionState.clear()
            else selectionState = FluidSelectionState(FluidSelectionMode.Explicit(visibleIds))
          }),
          onDone = {
            selectionState.clear()
            selecting = false
          },
          labels = if (allSelected) selectionLabels.copy(selectAll = selectionLabels.deselectAll) else selectionLabels,
        ) {
          button(
            id = "bulk-delete",
            icon = FluidIcons.Delete,
            label = deleteLabel,
            caption = deleteLabel,
            role = FluidButtonRole.Destructive,
            placement = FluidToolbarPlacement.BottomBar,
            enabled = selectedIds.isNotEmpty(),
            onClick = { pendingBulkIds = selectedIds.toLongArray() },
          )
        }
      } else {
        if (syncAvailability == SyncAvailability.Ready) {
          sync(
            status = syncStatus,
            onRetry = { container.appScope.launch { container.syncCoordinator.syncNow() } },
          )
        }
        if (!sessions.isNullOrEmpty()) {
          selectButton(
            onClick = { selecting = true },
            label = selectionLabels.select,
          )
        }
      }
    },
  ) {
    if (conflicts.isNotEmpty()) {
      item(key = "sync-conflicts") {
        FluidInlineMessage(
          title = stringResource(R.string.sync_conflict_title),
          message = pluralStringResource(R.plurals.sync_conflict_banner_message, conflicts.size, conflicts.size),
          tone = FluidTone.Warning,
          action = stringResource(R.string.sync_conflict_action),
          onClick = { activeConflictKey = conflicts.first().key },
          glass = true,
        )
      }
    }

    if (trace != null && trace.size >= 2) {
      item(key = "live-header") {
        FluidSectionHeader(
          title = stringResource(if (slice.isMeasuring) R.string.history_live_header_measuring else R.string.history_live_header_last),
          detail = stringResource(R.string.history_live_detail, prefs.weighting.unitLabel()),
        )
      }
      item(key = "live") {
        FluidCard(glass = true) {
          FluidGlassTabs(
            options = TraceRange.entries,
            selected = range,
            onSelect = { range = it },
            size = FluidGlassTabsSize.Compact,
            scrollable = true,
            label = { rangeLabels.getValue(it) },
          )
          val count = range.seconds?.coerceAtMost(trace.size) ?: trace.size
          val from = trace.size - count
          val offset = slice.offsetDb
          fun sliceArray(source: FloatArray) = FloatArray(count) { dbfsToSpl(source[from + it], offset) }
          val startMillis = slice.startedAt + from * 1000L
          val endMillis = slice.startedAt + trace.size * 1000L
          LevelLineChart(
            eq = sliceArray(trace.eq),
            max = sliceArray(trace.max),
            min = sliceArray(trace.min),
            palette = palette,
            timeLabels = listOf(
              TimeLabel(0f, formatHourMinute(startMillis, locale = locale)),
              TimeLabel(1f, if (slice.isMeasuring) stringResource(R.string.label_now) else formatHourMinute(endMillis, locale = locale)),
            ),
          )
          Text(
            text = stringResource(R.string.history_live_caption),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }

    val allSessions = sessions
    val shownSessions = filteredSessions
    when {
      allSessions == null || shownSessions == null -> Unit
      allSessions.isEmpty() -> item(key = "empty") {
        FluidCard(glass = true) {
          FluidEmptyState(
            title = stringResource(R.string.history_empty_title),
            detail = stringResource(R.string.history_empty_detail),
          )
          if (!slice.isMeasuring) {
            val sourceModifier = if (isFront) Modifier.fluidPermissionSource(meter.micPermission) else Modifier
            FluidButton(
              text = stringResource(R.string.action_start_measuring),
              onClick = meter.start,
              fillWidth = true,
              modifier = sourceModifier,
              haptic = null,
            )
          }
        }
      }
      else -> {
        item(key = "search-and-sort") {
          val quickResults = remember(shownSessions, query, selectedFilter, locale, todayShort, yesterdayShort) {
            shownSessions.take(6).map { entry ->
              val offset = entry.session.offsetDb
              val isRawDbfs = isRawDbfsSession(entry.session.source, offset)
              val leq = entry.leqA?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
              val name = entry.session.name ?: formatSessionStart(
                entry.session.startedAt, todayShort, yesterdayShort, locale = locale,
              )
              val unit = FrequencyWeighting.A.unitLabel(rawDbfs = isRawDbfs)
              FluidSearchResultItem(
                id = entry.session.id.toString(),
                title = name,
                subtitle = "${formatDurationWords(entry.session.durationSeconds)} · Leq ${formatDb(leq, locale = locale)} $unit",
                categoryId = selectedFilter,
                icon = FluidIcons.GraphicEq,
              )
            }
          }
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FluidExpandableSearch(
              query = query,
              onQueryChange = { query = it },
              results = quickResults,
              onResultClick = { result ->
                result.id.toLongOrNull()?.let { id ->
                  query = ""
                  onOpenSession(id)
                }
              },
              categories = categories,
              selectedCategoryId = selectedFilter,
              onCategorySelect = { selectedFilter = it },
              placeholder = stringResource(R.string.history_search_placeholder),
              emptyMessage = stringResource(R.string.history_search_empty),
              modifier = Modifier.fillMaxWidth(),
            )
            FluidSelect(
              options = sortOptions,
              selected = sortOrder,
              onSelect = { sortOrder = it },
              label = stringResource(R.string.history_sort_label),
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }

        if (shownSessions.isEmpty()) {
          item(key = "filter-empty") {
            FluidCard(glass = true) {
              FluidEmptyState(
                title = stringResource(R.string.history_search_empty),
                detail = stringResource(R.string.history_filter_empty_detail),
              )
            }
          }
        } else if (sortOrder == HistorySort.Newest) {
          val byDay = shownSessions.groupBy { dayOf(it.session.startedAt) }
          byDay.forEach { (day, items) ->
            item(key = "day-$day") {
              FluidSectionHeader(title = formatDayTitle(day, todayTitle, yesterdayTitle, today = today, locale = locale))
            }
            fluidGlassGroups(items, key = "group-$day") { entry ->
              key(entry.session.id) {
                SessionHistoryRow(
                  entry = entry,
                  criterion = prefs.doseCriterion,
                  palette = palette,
                  locale = locale,
                  dangerColor = dangerColor,
                  deleteLabel = deleteLabel,
                  selecting = selecting,
                  checked = selectionState.isSelected(entry.session.id),
                  activeDetail = entry.session.id == selectedDetailId,
                  onClick = {
                    if (selecting) selectionState.toggle(entry.session.id) else onOpenSession(entry.session.id)
                  },
                  onRequestDelete = { pendingDeleteId = entry.session.id },
                )
              }
            }
          }
        } else {
          fluidGlassGroups(shownSessions, key = "sorted-${sortOrder.name}") { entry ->
            key(entry.session.id) {
              SessionHistoryRow(
                entry = entry,
                criterion = prefs.doseCriterion,
                palette = palette,
                locale = locale,
                dangerColor = dangerColor,
                deleteLabel = deleteLabel,
                selecting = selecting,
                checked = selectionState.isSelected(entry.session.id),
                activeDetail = entry.session.id == selectedDetailId,
                onClick = {
                  if (selecting) selectionState.toggle(entry.session.id) else onOpenSession(entry.session.id)
                },
                onRequestDelete = { pendingDeleteId = entry.session.id },
              )
            }
          }
        }
      }
    }
  }

  val pendingDelete = remember(pendingDeleteId, sessions) {
    pendingDeleteId?.let { id -> sessions?.firstOrNull { it.session.id == id } }
  }
  pendingDelete?.let { item ->
    val displayName = item.session.name ?: formatSessionStart(item.session.startedAt)
    DeleteSessionAlert(
      message = stringResource(R.string.delete_session_message_named, displayName),
      onDismiss = { pendingDeleteId = null },
      onConfirm = {
        val id = item.session.id
        pendingDeleteId = null
        onSessionDeleted(setOf(id))
        container.appScope.launch { container.sessions.delete(id) }
      },
    )
  }

  // Cancel the alert if a target disappears. Never replace the set under an open confirmation.
  if (pendingBulk != null && pendingBulk == selectedIds) {
    DeleteSessionAlert(
      message = pluralStringResource(R.plurals.delete_sessions_bulk_message, pendingBulk.size, pendingBulk.size),
      onDismiss = { pendingBulkIds = null },
      onConfirm = {
        val ids = pendingBulk
        pendingBulkIds = null
        selectionState.clear()
        selecting = false
        onSessionDeleted(ids)
        container.appScope.launch { container.sessions.deleteMany(ids) }
      },
    )
  }

  val activeConflict = remember(activeConflictKey, conflicts) {
    activeConflictKey?.let { k -> conflicts.firstOrNull { it.key == k } }
  }
  val thisDeviceLabel = stringResource(R.string.sync_device_this)
  val otherDeviceLabel = stringResource(R.string.sync_device_other)
  val otherDeviceNumberedTemplate = stringResource(R.string.sync_device_other_numbered)
  val copySuffix = stringResource(R.string.sync_conflict_copy_suffix)
  val copyCreatedTitle = stringResource(R.string.sync_conflict_title)
  val copyCreatedMessage = stringResource(R.string.sync_conflict_copy_created)
  val defaultSessionTitle = stringResource(R.string.session_default_title)
  val activeChoice = remember(
    activeConflict, thisDeviceLabel, otherDeviceLabel, otherDeviceNumberedTemplate, defaultSessionTitle, todayShort, yesterdayShort, locale,
  ) {
    activeConflict?.let { item ->
      val fallback = item.startedAt?.let { formatSessionStart(it, todayShort, yesterdayShort, locale = locale) }
        ?: defaultSessionTitle
      item.toVersionChoice(
        fallbackTitle = fallback,
        thisDeviceLabel = thisDeviceLabel,
        otherDeviceSingleLabel = otherDeviceLabel,
        otherDeviceNumberedLabel = { n -> String.format(locale, otherDeviceNumberedTemplate, n) },
      )
    }
  }
  FluidVersionChoiceSheet(
    choice = activeChoice,
    onDecision = { decision ->
      val item = activeConflict ?: return@FluidVersionChoiceSheet
      scope.launch {
        when (val res = container.syncCoordinator.resolveConflict(item, decision, copySuffix = copySuffix)) {
          is SyncResolution.Resolved -> {
            activeConflictKey = null
            if (res.copies.isNotEmpty()) {
              notifications?.show(
                FluidNotification(
                  id = "sync-conflict-copy",
                  title = copyCreatedTitle,
                  message = copyCreatedMessage,
                  tone = FluidNotificationTone.Success,
                ),
              )
            }
          }
          SyncResolution.NotFound -> activeConflictKey = null
          is SyncResolution.Stale -> if (res.current == null) activeConflictKey = null
        }
      }
    },
    onDismissRequest = { activeConflictKey = null },
  )
}

@Composable
private fun SessionHistoryRow(
  entry: SessionListItem,
  criterion: DoseCriterion,
  palette: dev.pampa.pampasounds.ui.theme.LevelPalette,
  locale: java.util.Locale,
  dangerColor: androidx.compose.ui.graphics.Color,
  deleteLabel: String,
  selecting: Boolean,
  checked: Boolean,
  activeDetail: Boolean,
  onClick: () -> Unit,
  onRequestDelete: () -> Unit,
) {
  val offset = entry.session.offsetDb
  val isRawDbfs = isRawDbfsSession(entry.session.source, offset)
  val unit = FrequencyWeighting.A.unitLabel(rawDbfs = isRawDbfs)
  val leq = entry.leqA?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
  val max = entry.maxA?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
  val doseValue = if (criterion == DoseCriterion.Osha) entry.session.doseOsha else entry.session.doseNiosh
  val dose = doseValue?.takeIf { it >= 1 }
  val swipeState = rememberFluidSwipeState()
  val latestDelete by rememberUpdatedState(onRequestDelete)
  val deleteSwipe = remember(entry.session.id, deleteLabel, dangerColor) {
    FluidSwipeAction(
      label = deleteLabel,
      icon = FluidIcons.Delete,
      color = dangerColor,
      removesItem = false,
      onAction = { latestDelete() },
    )
  }

  FluidListRow(
    title = entry.session.name ?: formatSessionStart(entry.session.startedAt),
    subtitle = stringResource(
      R.string.history_row_subtitle_unit,
      formatDurationWords(entry.session.durationSeconds),
      formatDb(leq, locale = locale),
      unit,
    ),
    meta = if (dose != null) {
      stringResource(R.string.history_row_meta_dose_unit, formatDb(max, locale = locale), unit, formatPercent(dose, locale))
    } else {
      stringResource(R.string.history_row_meta_unit, formatDb(max, locale = locale), unit)
    },
    selected = activeDetail || (selecting && checked),
    tone = if (isRawDbfs) FluidTone.Neutral else (leq?.let { palette.toneFor(it) } ?: FluidTone.Neutral),
    leading = {
      if (selecting) {
        // Pure visual selection mark so TalkBack focuses the row once instead of two duplicate toggles.
        FluidSelectionMark(selected = checked, contentDescription = null)
      } else {
        Icon(FluidIcons.GraphicEq, contentDescription = null)
      }
    },
    onClick = onClick,
    modifier = if (!selecting) {
      Modifier.fluidSwipeActions(state = swipeState, endAction = deleteSwipe)
    } else {
      Modifier
    },
    contextActions = if (!selecting) {
      { listOf(deleteSwipe.asContextAction(destructive = true)) }
    } else {
      null
    },
  )
}

private fun dayOf(epochMillis: Long): LocalDate =
  Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()
