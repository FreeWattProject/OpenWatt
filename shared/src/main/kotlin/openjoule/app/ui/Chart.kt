package openjoule.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

data class Series(val label: String, val color: Color, val points: List<Pair<Double, Double>>, val dashed: Boolean = false)

/** A plain line chart: x in minutes, y in °C. No chart library, so nothing else to download. */
@Composable
fun LineChart(series: List<Series>, modifier: Modifier = Modifier, markers: List<Pair<Double, String>> = emptyList()) {
    val all = series.flatMap { it.points }
    if (all.isEmpty()) {
        Text("No data yet", modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
        return
    }
    val xMin = all.minOf { it.first }
    val xMax = maxOf(all.maxOf { it.first }, xMin + 1)
    val yMin = kotlin.math.floor(all.minOf { it.second } - 1)
    val yMax = kotlin.math.ceil(all.maxOf { it.second } + 1)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val text = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("%.0f °C".format(yMax), style = MaterialTheme.typography.labelSmall, color = text)
            Spacer(Modifier.weight(1f))
            Text("%.0f min".format(xMax - xMin), style = MaterialTheme.typography.labelSmall, color = text)
        }
        Canvas(Modifier.fillMaxWidth().height(200.dp)) {
            fun px(x: Double) = ((x - xMin) / (xMax - xMin) * size.width).toFloat()
            fun py(y: Double) = (size.height - (y - yMin) / (yMax - yMin) * size.height).toFloat()
            var g = yMin
            val step = if (yMax - yMin > 30) 10.0 else 5.0
            g = kotlin.math.ceil(g / step) * step
            while (g <= yMax) {
                drawLine(grid, Offset(0f, py(g)), Offset(size.width, py(g)), strokeWidth = 1f)
                g += step
            }
            for ((x, _) in markers) {
                drawLine(grid, Offset(px(x), 0f), Offset(px(x), size.height), strokeWidth = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            }
            for (s in series) {
                if (s.points.size < 2) continue
                val path = Path()
                s.points.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(px(x), py(y)) else path.lineTo(px(x), py(y)) }
                drawPath(
                    path,
                    s.color,
                    style = Stroke(width = 4f, pathEffect = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(12f, 10f)) else null),
                )
            }
        }
        Text("%.0f °C".format(yMin), style = MaterialTheme.typography.labelSmall, color = text)
        Row(Modifier.padding(top = 4.dp)) {
            for (s in series) {
                Canvas(Modifier.size(12.dp).padding(top = 4.dp)) { drawRect(s.color) }
                Text(" ${s.label}", style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.width(12.dp))
            }
        }
    }
}
