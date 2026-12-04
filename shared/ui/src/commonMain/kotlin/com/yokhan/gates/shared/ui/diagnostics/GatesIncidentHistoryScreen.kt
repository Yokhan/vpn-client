package com.yokhan.gates.shared.ui.diagnostics

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.yokhan.gates.shared.ui.design.YokhanLightPalette
import com.yokhan.gates.shared.ui.design.YokhanPalette
import com.yokhan.gates.shared.ui.design.YokhanSpacePalette
import com.yokhan.gates.shared.ui.design.yokhanPalette
import com.yokhan.gates.shared.ui.route.YokhanBody
import com.yokhan.gates.shared.ui.route.YokhanHeadline
import com.yokhan.gates.shared.ui.route.YokhanRouteButton
import com.yokhan.gates.shared.ui.route.YokhanRouteCard
import com.yokhan.gates.shared.ui.route.YokhanRouteFrame
import kotlinx.coroutines.delay
import kotlin.time.TimeSource

internal const val INCIDENT_EXPORT_DEBOUNCE_MILLIS: Long = 1_000L

internal fun resolveIncidentHistoryPalette(
    provided: YokhanPalette,
    framePalette: YokhanPalette,
    spaceActive: Boolean,
): YokhanPalette =
    if (provided == YokhanLightPalette && spaceActive) framePalette else provided

internal class IncidentExportGuard(
    private val cooldownMillis: Long = INCIDENT_EXPORT_DEBOUNCE_MILLIS,
    private val nowMillis: () -> Long = defaultMonotonicMillis(),
) {
    private var inFlight: Boolean = false
    private var lastCompletedAtMillis: Long? = null

    fun canTrigger(loading: Boolean, exporting: Boolean): Boolean {
        if (loading || exporting || inFlight) return false
        val last = lastCompletedAtMillis ?: return true
        return (nowMillis() - last) >= cooldownMillis
    }

    fun tryTrigger(loading: Boolean, exporting: Boolean, action: () -> Unit): Boolean {
        if (!canTrigger(loading, exporting)) return false
        inFlight = true
        lastCompletedAtMillis = nowMillis()
        try {
            action()
        } finally {
            lastCompletedAtMillis = nowMillis()
            inFlight = false
        }
        return true
    }

    fun reset() {
        inFlight = false
        lastCompletedAtMillis = null
    }

    companion object {
        private fun defaultMonotonicMillis(): () -> Long {
            val origin = TimeSource.Monotonic.markNow()
            return { origin.elapsedNow().inWholeMilliseconds }
        }
    }
}

@Immutable
data class GatesIncidentHistoryItem(
    val id: String,
    val capturedAt: String,
    val outcome: String,
    val eventCount: Int,
    val incomplete: Boolean,
)

@Immutable
data class GatesIncidentHistoryLabels(
    val title: String = "История",
    val systemLabel: String = "GATES",
    val refresh: String = "Обновить",
    val loading: String = "Загрузка…",
    val empty: String = "Сохранённых сбоев пока нет.",
    val eventCountPrefix: String = "Событий",
    val incomplete: String = "Запись неполная",
    val exportReport: String = "Экспорт отчёта",
    val showMore: String = "Показать ещё",
) {
    companion object {
        val Russian = GatesIncidentHistoryLabels()
    }
}

fun gatesIncidentOutcome(status: String, recovered: Boolean, recording: Boolean): String = when {
    recording -> "Сбой записывается"
    recovered -> "Связь восстановилась"
    status.uppercase() == "INTERRUPTED" -> "Запись прервана"
    status.uppercase() == "ENDED" -> "Подключение завершено"
    status.uppercase() == "CONFIRMED" -> "Обнаружен сбой"
    else -> "Возможный сбой"
}

/** Platform adapters own local reads and exports; this screen cannot control a tunnel. */
@Composable
fun GatesIncidentHistoryScreen(
    items: List<GatesIncidentHistoryItem>,
    loading: Boolean,
    message: String,
    palette: YokhanPalette = yokhanPalette(spaceActive = false),
    spaceActive: Boolean = false,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onExport: (String) -> Unit,
    modifier: Modifier = Modifier,
    pageSize: Int = 8,
    labels: GatesIncidentHistoryLabels = GatesIncidentHistoryLabels.Russian,
    exporting: Boolean = false,
) {
    val effectivePageSize = pageSize.coerceAtLeast(1)
    var visibleCount by rememberSaveable(effectivePageSize) { mutableStateOf(effectivePageSize) }
    val effectiveSpaceActive = spaceActive || palette.background == YokhanSpacePalette.background
    val visibleItems = items.take(visibleCount)
    val exportGuard = remember { IncidentExportGuard(cooldownMillis = INCIDENT_EXPORT_DEBOUNCE_MILLIS) }
    var exportDebouncing by remember { mutableStateOf(false) }
    var exportDebounceEpoch by remember { mutableStateOf(0) }
    val actionsBusy = loading || exporting

    LaunchedEffect(exportDebounceEpoch) {
        if (exportDebounceEpoch > 0) {
            delay(INCIDENT_EXPORT_DEBOUNCE_MILLIS)
            exportDebouncing = false
        }
    }

    YokhanRouteFrame(
        title = labels.title,
        systemLabel = labels.systemLabel,
        spaceActive = effectiveSpaceActive,
        onMenuClick = onBack,
        onBack = onBack,
        modifier = modifier,
    ) { frameColors, typography ->
        val colors = resolveIncidentHistoryPalette(palette, frameColors, effectiveSpaceActive)
        YokhanRouteButton(
            labels.refresh,
            false,
            !actionsBusy,
            colors,
            typography,
            onRefresh,
            Modifier.fillMaxWidth().testTag("history.refresh"),
        )
        if (message.isNotBlank()) YokhanBody(message, colors, typography)
        if (loading) {
            YokhanBody(labels.loading, colors, typography)
        } else if (items.isEmpty() && message.isBlank()) {
            YokhanBody(labels.empty, colors, typography)
        }
        visibleItems.forEach { item ->
            YokhanRouteCard(item.capturedAt, colors, typography) {
                YokhanHeadline(item.outcome, colors, typography)
                YokhanBody("${labels.eventCountPrefix}: ${item.eventCount}", colors, typography)
                if (item.incomplete) YokhanBody(labels.incomplete, colors, typography)
                YokhanRouteButton(
                    labels.exportReport,
                    false,
                    !actionsBusy && !exportDebouncing,
                    colors,
                    typography,
                    {
                        exportGuard.tryTrigger(loading = loading, exporting = exporting) {
                            exportDebouncing = true
                            exportDebounceEpoch += 1
                            onExport(item.id)
                        }
                    },
                    Modifier.fillMaxWidth().testTag("history.export.${item.id}"),
                )
            }
        }
        val remaining = items.size - visibleItems.size
        if (remaining > 0) {
            YokhanRouteButton(
                "${labels.showMore} ($remaining)",
                false,
                !actionsBusy,
                colors,
                typography,
                { visibleCount += effectivePageSize },
                Modifier.fillMaxWidth().testTag("history.show-more"),
            )
        }
    }
}
