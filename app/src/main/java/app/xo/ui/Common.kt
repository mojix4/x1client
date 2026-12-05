package app.xo.ui

import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun XoCard(modifier: Modifier = Modifier, accent: Color? = null, content: @Composable () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Xo.Card)
            .border(if (accent != null) 1.5.dp else 1.dp, accent ?: Xo.Line, RoundedCornerShape(22.dp))
    ) { content() }
}

@Composable
fun RoundIcon(icon: ImageVector, desc: String, onClick: () -> Unit, tint: Color = LocalAccent.current.color) {
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(Xo.Card2).border(1.dp, Xo.Line, CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, desc, tint = tint, modifier = Modifier.size(20.dp)) }
}

@Composable
fun Chip(text: String, color: Color = LocalAccent.current.color, ltr: Boolean = false) {
    Text(
        text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium,
        style = androidx.compose.material3.LocalTextStyle.current.copy(
            textDirection = if (ltr) androidx.compose.ui.text.style.TextDirection.Ltr else androidx.compose.ui.text.style.TextDirection.Rtl),
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.12f)).padding(horizontal = 9.dp, vertical = 2.dp)
    )
}

@Composable
fun SectionTitle(text: String, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Xo.Soft, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        action?.invoke()
    }
}

@Composable
fun xoFieldColors(accent: Color = LocalAccent.current.color) = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = accent, unfocusedBorderColor = Xo.Line, cursorColor = accent,
    focusedLabelColor = accent, unfocusedLabelColor = Xo.Soft,
)

@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, placeholder: String = "", lines: Int = 1, ltr: Boolean = false) {
    if (ltr) {
        // 0.4.6: links are typed in a left-to-right box of its own, instead of a
        // left-to-right text inside the right-to-left screen (the manual-config box hung on some phones)
        val rtlLabel = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Rtl)
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
            OutlinedTextField(
                value, onChange, label = { Text(label, style = rtlLabel) },
                placeholder = { if (placeholder.isNotEmpty()) Text(placeholder, color = Xo.Dim) },
                singleLine = lines == 1, minLines = 1, maxLines = if (lines == 1) 1 else 6,
                colors = xoFieldColors(), shape = RoundedCornerShape(14.dp),
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 12.sp),
                modifier = Modifier.fillMaxWidth().then(if (lines > 1) Modifier.heightIn(min = (lines * 22 + 20).dp) else Modifier)
            )
        }
        return
    }
    OutlinedTextField(
        value, onChange, label = { Text(label) },
        placeholder = { if (placeholder.isNotEmpty()) Text(placeholder, color = Xo.Dim) },
        singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 8,
        colors = xoFieldColors(), shape = RoundedCornerShape(14.dp),
        textStyle = androidx.compose.ui.text.TextStyle(
            fontFamily = Vazir, fontSize = 15.sp,
            textDirection = androidx.compose.ui.text.style.TextDirection.Content,
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun XoDialog(
    title: String, onDismiss: () -> Unit, confirm: String, onConfirm: () -> Unit,
    dismiss: String = "انصراف", danger: Boolean = false, content: @Composable () -> Unit,
) {
    val accent = LocalAccent.current.color
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Xo.Card, shape = RoundedCornerShape(26.dp),
        title = { Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp) },
        text = { Column { content() } },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = if (danger) Xo.Bad else accent, fontWeight = FontWeight.Bold) } },
        dismissButton = if (dismiss.isEmpty()) null else ({ TextButton(onClick = onDismiss) { Text(dismiss, color = Xo.Soft) } }),
    )
}

@Composable
fun Gap(h: Int) = Spacer(Modifier.height(h.dp))

fun bytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024 * 1024 -> "%.1f KB".format(n / 1024.0)
    n < 1024L * 1024 * 1024 -> "%.1f MB".format(n / 1048576.0)
    else -> "%.2f GB".format(n / 1073741824.0)
}


/** Runs [block] now and then every [everyMs], only while the screen is in front;
 *  it stops when the app is minimised or the tab changes, and restarts when [keys] change. */
@androidx.compose.runtime.Composable
fun LiveLoop(vararg keys: Any?, everyMs: Long, block: suspend () -> Unit) {
    @Suppress("DEPRECATION")
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.LaunchedEffect(owner, *keys) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) { block(); kotlinx.coroutines.delay(everyMs) }
        }
    }
}

/** Shown once after a crash: the report, and a button that copies it for us. */
@Composable
fun CrashDialog(text: String, close: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    XoDialog("X1 دفعه‌ی قبل بسته شد", close, "کپی", {
        try {
            (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText("X1 crash", text))
        } catch (_: Exception) {}
        close()
    }, dismiss = "بستن") {
        Text("گزارش خطا پایین است. «کپی» را بزنید و برای ما بفرستید تا درستش کنیم.", color = Xo.Soft, fontSize = 13.sp)
        Gap(8)
        Box(
            Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(12.dp)).background(Xo.Bg)
                .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(10.dp)
        ) {
            Text(
                text, color = Xo.Ink, fontSize = 10.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
            )
        }
    }
}
