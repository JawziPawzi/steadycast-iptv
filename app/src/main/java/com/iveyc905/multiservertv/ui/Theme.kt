package com.iveyc905.multiservertv.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iveyc905.multiservertv.R

object Ink {
    val Ground = Color(0xFF0E1416)
    val Bar = Color(0xFF131B1E)
    val Panel = Color(0xFF151E21)
    val Card = Color(0xFF182226)
    val Raised = Color(0xFF26343A)
    val Notice = Color(0xFF1B2A2C)
    val Text = Color(0xFFEEF3F2)
    val Muted = Color(0xFFA9B8B8)
    val Focus = Color(0xFFFFC163)
    val OnFocus = Color(0xFF14191A)
    val Good = Color(0xFF7FD6C6)
    val Bad = Color(0xFFFF9C8A)
    val Line = Color(0xFF5F7074)
}

val LocalIsTv = staticCompositionLocalOf { false }

private val Instrument = FontFamily(
    Font(R.font.instrument_sans_regular, FontWeight.Normal),
    Font(R.font.instrument_sans_medium, FontWeight.Medium),
    Font(R.font.instrument_sans_semibold, FontWeight.SemiBold),
    Font(R.font.instrument_sans_bold, FontWeight.Bold),
)

@Composable
fun AppTheme(tv: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ink.Focus, onPrimary = Ink.OnFocus, background = Ink.Ground, onBackground = Ink.Text,
            surface = Ink.Ground, onSurface = Ink.Text, onSurfaceVariant = Ink.Muted, outline = Ink.Line, error = Ink.Bad,
        ),
    ) {
        CompositionLocalProvider(
            LocalIsTv provides tv,
            LocalContentColor provides Ink.Text,
            LocalTextStyle provides TextStyle(fontFamily = Instrument, fontSize = 16.sp),
            content = content,
        )
    }
}

/** Sizes are given as phone, then TV. */
@Composable
fun Label(
    text: String,
    size: Pair<Int, Int> = 16 to 18,
    modifier: Modifier = Modifier,
    weight: FontWeight = FontWeight.Normal,
    color: Color = LocalContentColor.current,
    lines: Int = Int.MAX_VALUE,
) {
    val sp = if (LocalIsTv.current) size.second else size.first
    Text(
        text, modifier, color = color, fontSize = sp.sp, lineHeight = (sp * 1.35f).sp, fontWeight = weight,
        maxLines = lines, overflow = TextOverflow.Ellipsis,
    )
}

/** The one clickable surface in the app. On TV it turns amber when the remote is on it. */
@Composable
fun Tap(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    background: Color = Color.Transparent,
    content: Color = Ink.Text,
    shape: Shape = RoundedCornerShape(14.dp),
    align: Alignment = Alignment.Center,
    label: String? = null,
    onFocus: () -> Unit = {},
    body: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val lit = focused && LocalIsTv.current
    Box(
        modifier
            .onFocusChanged { if (it.isFocused && !focused) onFocus(); focused = it.isFocused }
            .clip(shape)
            .background(if (lit) Ink.Focus else background)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = align,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (lit) Ink.OnFocus else content, content = body)
    }
}

@Composable
fun Glyph(@DrawableRes id: Int, description: String?, size: Dp = 24.dp) =
    Icon(painterResource(id), description, Modifier.size(size))
