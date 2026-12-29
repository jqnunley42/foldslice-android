package com.foldslice.app.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.foldslice.app.MainActivity
import com.foldslice.app.data.CachedPrinterTelemetry
import com.foldslice.app.data.FoldSlicePreferencesRepository
import com.foldslice.app.data.RecentPlateSummary
import com.foldslice.app.security.TinkCredentialVault
import com.foldslice.bambulan.model.BambuHmsAlert
import com.foldslice.bambulan.model.HmsSeverity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Responsive size breakpoints supported by [FoldSliceGlanceWidget].
 */
object FoldSliceWidgetSizes {
    val COMPACT: DpSize = DpSize(140.dp, 110.dp)
    val EXPANDED: DpSize = DpSize(250.dp, 180.dp)
}

/**
 * Triggers immediate refresh of all pinned [FoldSliceGlanceWidget] instances after a slice or
 * preference update.
 */
suspend fun updateFoldSliceWidgets(context: Context) {
    FoldSliceGlanceWidget().updateAll(context.applicationContext)
}

/**
 * Glance [ActionCallback] wired to the Expanded widget's on-demand LAN Refresh button.
 *
 * Delegates all networking to [PrinterStatusRefreshWorker] without starting any foreground service.
 */
class RefreshPrinterTelemetryAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        PrinterStatusRefreshWorker.enqueueOneShot(context)
    }
}

/**
 * Responsive Material 3 Jetpack Glance home screen widget displaying recent sliced plates and
 * on-demand Bambu Lab LAN printer telemetry.
 */
class FoldSliceGlanceWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode =
        SizeMode.Responsive(
            setOf(
                FoldSliceWidgetSizes.COMPACT,
                FoldSliceWidgetSizes.EXPANDED,
            ),
        )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val prefs = FoldSlicePreferencesRepository.create(context).preferencesState.first()
        val hasSavedPrinter =
            withContext(Dispatchers.IO) {
                TinkCredentialVault.create(context).hasSavedPrinterProfile()
            }
        provideContent {
            GlanceTheme {
                val size = LocalSize.current
                val isExpanded =
                    size.width >= FoldSliceWidgetSizes.EXPANDED.width &&
                        size.height >= FoldSliceWidgetSizes.EXPANDED.height
                if (isExpanded) {
                    ExpandedWidgetContent(
                        recentPlates = prefs.recentPlates.take(EXPANDED_PLATE_COUNT),
                        telemetry = prefs.lastPrinterTelemetry,
                        hasSavedPrinter = hasSavedPrinter,
                    )
                } else {
                    CompactWidgetContent(
                        latestPlate = prefs.recentPlates.firstOrNull(),
                    )
                }
            }
        }
    }

    companion object {
        private const val EXPANDED_PLATE_COUNT: Int = 3
    }
}

@Composable
private fun CompactWidgetContent(latestPlate: RecentPlateSummary?) {
    Column(
        modifier =
        GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(16.dp)
            .padding(12.dp)
            .clickable(actionStartActivity<MainActivity>()),
        verticalAlignment = Alignment.Top,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "FoldSlice",
                style =
                TextStyle(
                    color = GlanceTheme.colors.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
            if (latestPlate != null) {
                PrinterBadgeChip(
                    badgeText =
                    WidgetFormatters.formatPrinterBadge(
                        printerName = latestPlate.printerName,
                        modelId = latestPlate.printerModelId,
                    ),
                )
            }
        }

        Spacer(modifier = GlanceModifier.height(6.dp))

        if (latestPlate == null) {
            Text(
                text = "No slices yet",
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
            Spacer(modifier = GlanceModifier.height(2.dp))
            Text(
                text = "Tap to open studio",
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 11.sp,
                ),
                maxLines = 1,
            )
        } else {
            Text(
                text = latestPlate.plateName,
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 2,
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
            val duration = WidgetFormatters.formatEstimatedDuration(latestPlate.estimatedTimeSeconds)
            val weight = WidgetFormatters.formatGrams(latestPlate.totalFilamentGrams)
            Text(
                text = "$duration • $weight",
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
            Text(
                text =
                "${WidgetFormatters.formatNozzleMm(latestPlate.nozzleMm)} • " +
                    "${latestPlate.layerCount} layers",
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 10.sp,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ExpandedWidgetContent(recentPlates: List<RecentPlateSummary>, telemetry: CachedPrinterTelemetry?, hasSavedPrinter: Boolean) {
    Column(
        modifier =
        GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(16.dp)
            .padding(12.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "FoldSlice",
                modifier = GlanceModifier.clickable(actionStartActivity<MainActivity>()),
                style =
                TextStyle(
                    color = GlanceTheme.colors.primary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
            Button(
                text = "Refresh",
                onClick = actionRunCallback<RefreshPrinterTelemetryAction>(),
                maxLines = 1,
            )
        }

        Spacer(modifier = GlanceModifier.height(6.dp))

        Column(
            modifier =
            GlanceModifier
                .fillMaxWidth()
                .clickable(actionStartActivity<MainActivity>()),
        ) {
            if (recentPlates.isEmpty()) {
                Text(
                    text = "No recent slices yet — tap to slice a 3D model.",
                    style =
                    TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 12.sp,
                    ),
                    maxLines = 2,
                )
            } else {
                recentPlates.forEachIndexed { index, plate ->
                    if (index > 0) {
                        Spacer(modifier = GlanceModifier.height(4.dp))
                    }
                    RecentPlateRow(plate = plate, isLatest = index == 0)
                }
            }
        }

        if (telemetry != null || hasSavedPrinter) {
            Spacer(modifier = GlanceModifier.height(8.dp))
            PrinterStatusCard(telemetry = telemetry)
        }
    }
}

@Composable
private fun RecentPlateRow(plate: RecentPlateSummary, isLatest: Boolean) {
    val bgColor =
        if (isLatest) {
            GlanceTheme.colors.surfaceVariant
        } else {
            GlanceTheme.colors.widgetBackground
        }
    Row(
        modifier =
        GlanceModifier
            .fillMaxWidth()
            .background(bgColor)
            .cornerRadius(10.dp)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(
                text = plate.plateName,
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = if (isLatest) 12.sp else 11.sp,
                    fontWeight = if (isLatest) FontWeight.Bold else FontWeight.Medium,
                ),
                maxLines = 1,
            )
            val duration = WidgetFormatters.formatEstimatedDuration(plate.estimatedTimeSeconds)
            val weight = WidgetFormatters.formatGrams(plate.totalFilamentGrams)
            val cost = WidgetFormatters.formatCostUsd(plate.totalCostUsd)
            Text(
                text = "$duration • $weight • $cost",
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 10.sp,
                ),
                maxLines = 1,
            )
        }
        Spacer(modifier = GlanceModifier.width(6.dp))
        PrinterBadgeChip(
            badgeText =
            WidgetFormatters.formatPrinterBadge(
                printerName = plate.printerName,
                modelId = plate.printerModelId,
            ),
        )
    }
}

@Composable
private fun PrinterBadgeChip(badgeText: String) {
    Text(
        text = badgeText,
        modifier =
        GlanceModifier
            .background(GlanceTheme.colors.primaryContainer)
            .cornerRadius(6.dp)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        style =
        TextStyle(
            color = GlanceTheme.colors.onPrimaryContainer,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
        ),
        maxLines = 1,
    )
}

@Composable
private fun PrinterStatusCard(telemetry: CachedPrinterTelemetry?) {
    Column(
        modifier =
        GlanceModifier
            .fillMaxWidth()
            .background(GlanceTheme.colors.secondaryContainer)
            .cornerRadius(10.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clickable(actionStartActivity<MainActivity>()),
    ) {
        if (telemetry == null) {
            Text(
                text = "LAN Printer Saved",
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSecondaryContainer,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Text(
                text = "Tap Refresh for on-demand LAN telemetry.",
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSecondaryContainer,
                    fontSize = 10.sp,
                ),
                maxLines = 1,
            )
            return@Column
        }

        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${telemetry.printerName} • ${telemetry.gcodeState}",
                modifier = GlanceModifier.defaultWeight(),
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSecondaryContainer,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Spacer(modifier = GlanceModifier.width(6.dp))
            Text(
                text =
                WidgetFormatters.formatLayerProgress(
                    currentLayer = telemetry.currentLayer,
                    totalLayers = telemetry.totalLayers,
                    progressPercent = telemetry.progressPercent,
                ),
                style =
                TextStyle(
                    color = GlanceTheme.colors.onSecondaryContainer,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }

        val chamberSuffix =
            telemetry.chamberTempC
                ?.let { temp ->
                    " • C ${WidgetFormatters.formatTemperature(temp)}"
                }.orEmpty()
        Text(
            text =
            "N ${WidgetFormatters.formatTemperature(telemetry.nozzleTempC)} • " +
                "B ${WidgetFormatters.formatTemperature(telemetry.bedTempC)}$chamberSuffix",
            style =
            TextStyle(
                color = GlanceTheme.colors.onSecondaryContainer,
                fontSize = 10.sp,
            ),
            maxLines = 1,
        )

        val topHmsAlert = telemetry.hmsAlerts.firstOrNull()
        if (topHmsAlert != null) {
            Spacer(modifier = GlanceModifier.height(4.dp))
            HmsAlertGlanceRow(alert = topHmsAlert, extraCount = (telemetry.hmsAlerts.size - 1).coerceAtLeast(0))
        }

        val errorMessage = telemetry.lastErrorMessage
        if (!errorMessage.isNullOrBlank()) {
            Text(
                text = errorMessage,
                style =
                TextStyle(
                    color = GlanceTheme.colors.error,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HmsAlertGlanceRow(alert: BambuHmsAlert, extraCount: Int) {
    val isCritical = alert.severity == HmsSeverity.FATAL || alert.severity == HmsSeverity.SERIOUS
    val bgColor = if (isCritical) GlanceTheme.colors.errorContainer else GlanceTheme.colors.surfaceVariant
    val fgColor = if (isCritical) GlanceTheme.colors.onErrorContainer else GlanceTheme.colors.onSurfaceVariant
    val suffix = if (extraCount > 0) " (+$extraCount)" else ""
    Row(
        modifier =
        GlanceModifier
            .fillMaxWidth()
            .background(bgColor)
            .cornerRadius(6.dp)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = alert.severity.name,
            style =
            TextStyle(
                color = fgColor,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Spacer(modifier = GlanceModifier.width(4.dp))
        Text(
            text = "${alert.title}$suffix",
            modifier = GlanceModifier.defaultWeight(),
            style =
            TextStyle(
                color = fgColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}
