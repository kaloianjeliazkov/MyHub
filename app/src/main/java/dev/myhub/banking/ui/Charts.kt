package dev.myhub.banking.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** One bar per column, each made of coloured segments stacked bottom-up. */
@Composable
fun StackedBarChart(
    labels: List<String>,
    stacks: List<List<Pair<Color, Float>>>,
    modifier: Modifier = Modifier,
    faded: List<Boolean> = emptyList(),
) {
    val max = stacks.maxOfOrNull { s -> s.sumOf { it.second.toDouble() } }?.toFloat()?.takeIf { it > 0f } ?: 1f
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(170.dp)) {
            val n = stacks.size.coerceAtLeast(1)
            val slot = size.width / n
            val barW = slot * 0.62f
            stacks.forEachIndexed { i, stack ->
                var top = size.height
                val x = i * slot + (slot - barW) / 2
                val alpha = if (faded.getOrNull(i) == true) 0.35f else 1f
                stack.forEach { (c, v) ->
                    val h = v / max * size.height
                    if (h > 0f) {
                        drawRect(c.copy(alpha = alpha), Offset(x, top - h), Size(barW, h))
                        top -= h
                    }
                }
            }
        }
        AxisLabels(labels)
    }
}

/** Two bars per column side by side (e.g. income vs expenses). */
@Composable
fun GroupedBarChart(
    labels: List<String>,
    a: List<Float>,
    b: List<Float>,
    colorA: Color,
    colorB: Color,
    modifier: Modifier = Modifier,
) {
    val max = (a + b).maxOrNull()?.takeIf { it > 0f } ?: 1f
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(170.dp)) {
            val n = labels.size.coerceAtLeast(1)
            val slot = size.width / n
            val barW = slot * 0.3f
            for (i in labels.indices) {
                val x = i * slot + slot * 0.18f
                val ha = (a.getOrNull(i) ?: 0f) / max * size.height
                val hb = (b.getOrNull(i) ?: 0f) / max * size.height
                drawRoundRect(colorA, Offset(x, size.height - ha), Size(barW, ha), CornerRadius(4f, 4f))
                drawRoundRect(colorB, Offset(x + barW + slot * 0.04f, size.height - hb), Size(barW, hb), CornerRadius(4f, 4f))
            }
        }
        AxisLabels(labels)
    }
}

@Composable
private fun AxisLabels(labels: List<String>) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        labels.forEach {
            Text(
                it,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}
