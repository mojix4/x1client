package app.xo.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Tab icons (Material Symbols paths, Apache 2.0), kept here so the app needs no icons-extended. */
object XoIcons {
    private fun icon(name: String, d: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(d), fill = SolidColor(Color.Black)).build()

    val Globe = icon(
        "globe",
        "M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zm6.93 6h-2.95c-.32-1.25-.78-2.45-1.38-3.56 1.84.63 3.37 1.91 4.33 3.56zM12 4.04c.83 1.2 1.48 2.53 1.91 3.96h-3.82c.43-1.43 1.08-2.76 1.91-3.96zM4.26 14C4.1 13.36 4 12.69 4 12s.1-1.36.26-2h3.38c-.08.66-.14 1.32-.14 2 0 .68.06 1.34.14 2H4.26zm.82 2h2.95c.32 1.25.78 2.45 1.38 3.56-1.84-.63-3.37-1.9-4.33-3.56zm2.95-8H5.08c.96-1.66 2.49-2.93 4.33-3.56C8.81 5.55 8.35 6.75 8.03 8zM12 19.96c-.83-1.2-1.48-2.53-1.91-3.96h3.82c-.43 1.43-1.08 2.76-1.91 3.96zM14.34 14H9.66c-.09-.66-.16-1.32-.16-2 0-.68.07-1.35.16-2h4.68c.09.65.16 1.32.16 2 0 .68-.07 1.34-.16 2zm.25 5.56c.6-1.11 1.06-2.31 1.38-3.56h2.95c-.96 1.65-2.49 2.93-4.33 3.56zM16.36 14c.08-.66.14-1.32.14-2 0-.68-.06-1.34-.14-2h3.38c.16.64.26 1.31.26 2s-.1 1.36-.26 2h-3.38z"
    )
    val Shield = icon(
        "shield",
        "M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4zm0 10.99h7c-.53 4.12-3.28 7.79-7 8.94V12H5V6.3l7-3.11v8.8z"
    )
    val Bolt = icon(
        "bolt",
        "M11 21h-1l1-7H7.5c-.58 0-.57-.32-.38-.66.19-.34.05-.08.07-.12C8.48 10.94 10.42 7.54 13 3h1l-1 7h3.5c.49 0 .56.33.47.51l-.07.15C12.96 17.55 11 21 11 21z"
    )
}

data class TabSpec(val name: String, val icon: ImageVector, val color: Color, val deep: Color)

val XoTabs = listOf(
    TabSpec("DNS", XoIcons.Globe, Xo.Gold, Xo.GoldDeep),
    TabSpec("VPN", XoIcons.Shield, Xo.Teal, Xo.TealDeep),
    TabSpec("WireGuard", XoIcons.Bolt, Xo.Violet, Xo.VioletDeep),
)

/**
 * Three tabs, each with its own icon and colour. The selected one sits on a
 * filled pill in its colour that slides between tabs; a green dot marks the
 * tab whose connection is on.
 */
@Composable
fun XoTabBar(sel: Int, connected: List<Boolean>, onSel: (Int) -> Unit) {
    val spec = XoTabs[sel.coerceIn(0, XoTabs.lastIndex)]
    val edge by animateColorAsState(spec.color.copy(alpha = 0.45f), tween(350), label = "edge")
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(50)).background(Xo.Card)
            .border(1.dp, edge, RoundedCornerShape(50)).padding(4.dp)
    ) {
        val w = maxWidth / XoTabs.size
        val x by animateDpAsState(w * sel, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow), label = "x")
        val fill by animateColorAsState(spec.color, tween(300), label = "fill")
        val fillDeep by animateColorAsState(spec.deep, tween(300), label = "deep")
        // the sliding pill (offset follows the layout direction, so it lines up in RTL too)
        Box(
            Modifier.offset(x = x).width(w).fillMaxHeight().clip(RoundedCornerShape(50))
                .background(Brush.linearGradient(listOf(fill, fillDeep)))
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            XoTabs.forEachIndexed { i, t ->
                val on = i == sel
                val fg by animateColorAsState(if (on) Xo.Bg else t.color.copy(alpha = 0.55f), tween(250), label = "fg$i")
                val txt by animateColorAsState(if (on) Xo.Bg else Xo.Soft.copy(alpha = 0.75f), tween(250), label = "tx$i")
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50))
                        .clickable(remember { MutableInteractionSource() }, indication = null) { onSel(i) },
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(t.icon, null, tint = fg, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            t.name, color = txt, fontSize = 12.5.sp, letterSpacing = 0.3.sp, maxLines = 1, softWrap = false,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                        )
                        if (connected.getOrElse(i) { false }) {
                            Spacer(Modifier.width(5.dp))
                            Box(
                                Modifier.size(8.dp).clip(CircleShape).background(Xo.Live)
                                    .border(1.5.dp, if (on) Xo.Bg else Xo.Card, CircleShape)
                            )
                        }
                    }
                }
            }
        }
    }
}
