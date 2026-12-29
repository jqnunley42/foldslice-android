package com.foldslice.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

private const val SCRUBBER_ALPHA = 0.90f
private const val VERTICAL_ROTATION_DEG = -90f
private const val MAX_DISCRETE_SLIDER_LAYERS = 40
private val MIN_TOUCH_SIZE = 48.dp
private val VERTICAL_SLIDER_LENGTH = 200.dp

/**
 * Computes discrete Slider tick count, suppressing per-layer tick rendering above
 * [MAX_DISCRETE_SLIDER_LAYERS] layers to avoid Material 3 Canvas jank on tall prints.
 */
internal fun computeLayerSliderSteps(layerCount: Int): Int =
    if (layerCount <= MAX_DISCRETE_SLIDER_LAYERS) (layerCount - 2).coerceAtLeast(0) else 0

/**
 * Right-edge tactile vertical layer scrubber for the unfolded 2-pane studio layout.
 */
@Composable
fun VerticalLayerScrubberBar(
    selectedLayerIndex: Int,
    layerCount: Int,
    currentZHeightMm: Double,
    onLayerSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (layerCount <= 0) return
    val maxIndex = (layerCount - 1).coerceAtLeast(0)
    val clampedIndex = selectedLayerIndex.coerceIn(0, maxIndex)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = SCRUBBER_ALPHA),
        tonalElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "L${clampedIndex + 1}/$layerCount",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            Text(
                text = String.format(Locale.US, "%.2fmm", currentZHeightMm),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            IconButton(
                onClick = { onLayerSelected((clampedIndex + 1).coerceAtMost(maxIndex)) },
                enabled = clampedIndex < maxIndex,
                modifier =
                Modifier
                    .size(MIN_TOUCH_SIZE)
                    .semantics { contentDescription = "Next layer" },
            ) {
                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = null)
            }

            Box(
                modifier =
                Modifier
                    .width(MIN_TOUCH_SIZE)
                    .height(VERTICAL_SLIDER_LENGTH),
                contentAlignment = Alignment.Center,
            ) {
                Slider(
                    value = clampedIndex.toFloat(),
                    onValueChange = { value -> onLayerSelected(value.roundToInt().coerceIn(0, maxIndex)) },
                    valueRange = 0f..maxIndex.toFloat().coerceAtLeast(1f),
                    steps = computeLayerSliderSteps(layerCount),
                    enabled = maxIndex > 0,
                    modifier =
                    Modifier
                        .graphicsLayer {
                            rotationZ = VERTICAL_ROTATION_DEG
                            transformOrigin = TransformOrigin(0.5f, 0.5f)
                        }.layout { measurable, constraints ->
                            val placeable =
                                measurable.measure(
                                    Constraints(
                                        minWidth = constraints.minHeight,
                                        maxWidth = constraints.maxHeight,
                                        minHeight = constraints.minWidth,
                                        maxHeight = constraints.maxWidth,
                                    ),
                                )
                            layout(placeable.height, placeable.width) {
                                placeable.place(
                                    x = -(placeable.width - placeable.height) / 2,
                                    y = -(placeable.height - placeable.width) / 2,
                                )
                            }
                        }.semantics { contentDescription = "Layer height scrubber" },
                )
            }

            IconButton(
                onClick = { onLayerSelected((clampedIndex - 1).coerceAtLeast(0)) },
                enabled = clampedIndex > 0,
                modifier =
                Modifier
                    .size(MIN_TOUCH_SIZE)
                    .semantics { contentDescription = "Previous layer" },
            ) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null)
            }
        }
    }
}

/**
 * Compact horizontal layer scrubber used on the Cover Screen viewport.
 */
@Composable
fun HorizontalLayerScrubberBar(
    selectedLayerIndex: Int,
    layerCount: Int,
    currentZHeightMm: Double,
    onLayerSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (layerCount <= 0) return
    val maxIndex = (layerCount - 1).coerceAtLeast(0)
    val clampedIndex = selectedLayerIndex.coerceIn(0, maxIndex)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = SCRUBBER_ALPHA),
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.padding(start = 6.dp)) {
                Text(
                    text = "L${clampedIndex + 1}/$layerCount",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = String.format(Locale.US, "%.2fmm", currentZHeightMm),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Slider(
                value = clampedIndex.toFloat(),
                onValueChange = { value -> onLayerSelected(value.roundToInt().coerceIn(0, maxIndex)) },
                valueRange = 0f..maxIndex.toFloat().coerceAtLeast(1f),
                steps = computeLayerSliderSteps(layerCount),
                enabled = maxIndex > 0,
                modifier =
                Modifier
                    .weight(1f)
                    .semantics { contentDescription = "Layer height scrubber" },
            )
        }
    }
}
