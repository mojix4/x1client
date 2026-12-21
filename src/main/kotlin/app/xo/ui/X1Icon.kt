package app.xo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The X1 mark: an X and a "1" drawn as an arrow pointing up, in gold
 * (the same paths as the Android launcher icon, res/drawable/ic_launcher_fg.xml).
 */
object X1Icon {
    private val gold = Brush.linearGradient(
        0f to Color(0xFFF0D9A8), 0.55f to Color(0xFFD4B37A), 1f to Color(0xFF8C6E3C),
        start = Offset(27f, 40f), end = Offset(81f, 68f),
    )

    private fun ImageVector.Builder.mark(): ImageVector.Builder = this
        .addPath(addPathNodes("M30,42.5 L50,65.5 M50,42.5 L30,65.5"), stroke = gold, strokeLineWidth = 4.6f, strokeLineCap = StrokeCap.Round)
        .addPath(addPathNodes("M71,66 L71,40 M62,49 L71,40 L80,49"), stroke = gold, strokeLineWidth = 4.6f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)

    /** The mark with the launcher icon's padding (108 viewport), for the top bar. */
    val Mark: ImageVector = ImageVector.Builder("x1", 108.dp, 108.dp, 108f, 108f).mark().build()

    /** The mark on its dark rounded tile, for the window and the tray. */
    val Tile: ImageVector = ImageVector.Builder("x1tile", 108.dp, 108.dp, 108f, 108f)
        .addPath(addPathNodes("M24,6 H84 A18,18 0 0 1 102,24 V84 A18,18 0 0 1 84,102 H24 A18,18 0 0 1 6,84 V24 A18,18 0 0 1 24,6 Z"),
            fill = Brush.radialGradient(listOf(Color(0xFF1E1C1A), Color(0xFF0A0A0C)), center = Offset(54f, 40f), radius = 80f))
        .addGroup(scaleX = 1.45f, scaleY = 1.45f, pivotX = 54f, pivotY = 54f)
        .mark()
        .clearGroup()
        .build()

}
