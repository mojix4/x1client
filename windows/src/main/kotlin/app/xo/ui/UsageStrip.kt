package app.xo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.xo.data.Usage

/**
 * 0.5.3: a sub's traffic and days left in one small line, and under it the
 * last 7 days as one stacked column a day (download violet, upload gold);
 * the chart can be turned off in settings (0.5.5). Shown only when the server sends subscription-userinfo.
 */
@Composable
fun UsageStrip(u: Usage, accent: Color, modifier: Modifier = Modifier, chart: Boolean = true) {
    val today = Usage.today()
    val week = u.week(today)
    val left = u.daysLeft()
    val line = buildString {
        append(Usage.size(u.used))
        if (u.total > 0) append(" از ").append(Usage.size(u.total))
        append(if (left == null) "  ·  بدون تاریخ پایان" else if (left == 0) "  ·  تمام شده" else "  ·  $left روز مانده")
    }
    val low = (u.total > 0 && u.used >= u.total * 0.9) || (left != null && left <= 3)
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(line, color = if (low) Xo.Bad else Xo.Soft, fontSize = 11.sp, modifier = Modifier.weight(1f))
            week.last()?.takeIf { it.first + it.second > 0 }?.let { (up, down) ->
                Text("امروز ↓${Usage.size(down)} ↑${Usage.size(up)}", color = Xo.Soft, fontSize = 10.sp)
            }
        }
        if (u.total > 0) {
            Spacer(Modifier.height(4.dp))
            val f = (u.used.toFloat() / u.total).coerceIn(0f, 1f)
            Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                drawRoundRect(Xo.Line, cornerRadius = CornerRadius(2f, 2f))
                // right to left: the used part starts at the right edge
                drawRoundRect(if (low) Xo.Bad else accent, topLeft = Offset(size.width * (1 - f), 0f),
                    size = Size(size.width * f, size.height), cornerRadius = CornerRadius(2f, 2f))
            }
        }
        // 0.5.6: drawn from the first reading on (empty days are a thin line), so it is there at once
        if (chart) {
            Spacer(Modifier.height(4.dp))
            val max = week.filterNotNull().maxOfOrNull { it.first + it.second }?.coerceAtLeast(1) ?: 1
            // 0.5.5: one wide column a day, download (violet) at the bottom and
            // upload (gold) on top of it, about half a fingertip tall
            Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                val slot = size.width / 7f
                val w = slot * 0.72f
                val r = CornerRadius(3f, 3f)
                week.forEachIndexed { i, d ->
                    // oldest on the right, today on the left (reads right to left)
                    val x = size.width - slot * (i + 1) + (slot - w) / 2
                    val a = if (i == week.lastIndex) 1f else 0.75f
                    if (d == null || d.first + d.second <= 0) {
                        drawRoundRect(Xo.Line, Offset(x, size.height - 2f), Size(w, 2f), r)
                        return@forEachIndexed
                    }
                    val total = (size.height * (d.first + d.second) / max).coerceAtLeast(2f)
                    val hd = total * d.second / (d.first + d.second)
                    val hu = total - hd
                    if (hu > 0f) drawRoundRect(Xo.Gold.copy(alpha = a), Offset(x, size.height - total), Size(w, hu + r.x), r)
                    drawRoundRect(Xo.Violet.copy(alpha = a), Offset(x, size.height - hd), Size(w, hd), r)
                }
            }
        }
    }
}
