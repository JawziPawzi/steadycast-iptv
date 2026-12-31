package com.iveyc905.understudy.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import com.iveyc905.understudy.R
import com.iveyc905.understudy.core.Accent
import com.iveyc905.understudy.core.Settings
import com.iveyc905.understudy.core.Size
import com.iveyc905.understudy.core.ThemeName

class Palette(
    val ground: Long, val bar: Long, val card: Long, val raised: Long, val notice: Long,
)

private fun paletteFor(t: ThemeName) = when (t) {
    ThemeName.MIDNIGHT -> Palette(0xFF0E1416, 0xFF131B1E, 0xFF182226, 0xFF26343A, 0xFF1B2A2C)
    ThemeName.GRAPHITE -> Palette(0xFF161718, 0xFF1D1E20, 0xFF242628, 0xFF373A3D, 0xFF2A2C2F)
    ThemeName.NAVY -> Palette(0xFF0B1220, 0xFF101A2C, 0xFF152138, 0xFF233456, 0xFF182844)
    ThemeName.BLACK -> Palette(0xFF000000, 0xFF0A0A0A, 0xFF121314, 0xFF26282A, 0xFF1A1C1D)
}

private fun accentFor(a: Accent) = when (a) {
    Accent.AMBER -> 0xFFFFC163
    Accent.TEAL -> 0xFF7FD6C6
    Accent.BLUE -> 0xFF8FC1FF
    Accent.CORAL -> 0xFFFF9F8C
    Accent.WHITE -> 0xFFF2F5F5
}

/** The app's colors. They follow the chosen theme, so read them inside composables. */
object Ink {
    private var palette by mutableStateOf(paletteFor(ThemeName.MIDNIGHT))
    private var accent by mutableStateOf(Color(accentFor(Accent.AMBER)))
    var textScale by mutableFloatStateOf(1f)
        private set

    val Ground get() = Color(palette.ground)
    val Bar get() = Color(palette.bar)
    val Panel get() = Color(palette.bar)
    val Card get() = Color(palette.card)
    val Raised get() = Color(palette.raised)
    val Notice get() = Color(palette.notice)
    val Focus get() = accent
    val Text = Color(0xFFEEF3F2)
    val Muted = Color(0xFFA9B8B8)
    val OnFocus = Color(0xFF14191A)
    val Good = Color(0xFF7FD6C6)
    val Bad = Color(0xFFFF9C8A)
    val Line = Color(0xFF6B7C80)

    fun use(s: Settings) {
        palette = paletteFor(s.theme)
        accent = Color(accentFor(s.accent))
        textScale = when (s.textSize) { Size.SMALL -> 0.9f; Size.MEDIUM -> 1f; Size.LARGE -> 1.15f }
    }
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
    val sp = (if (LocalIsTv.current) size.second else size.first) * Ink.textScale
    Text(
        text, modifier, color = color, fontSize = sp.sp, lineHeight = (sp * 1.35f).sp, fontWeight = weight,
        maxLines = lines, overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The one clickable surface in the app. On TV it takes the accent color when the remote is on it.
 * A press only counts if it also began here, so holding a button that opens a panel can't
 * press something inside that panel.
 */
@OptIn(ExperimentalFoundationApi::class)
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
    onHold: (() -> Unit)? = null,
    body: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    var down by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    val lit = focused && LocalIsTv.current
    Box(
        modifier
            .onFocusChanged { if (it.isFocused && !focused) onFocus(); focused = it.isFocused; if (!it.isFocused) down = false }
            .onPreviewKeyEvent { e ->
                if (!e.isOk()) return@onPreviewKeyEvent false
                val repeat = e.nativeKeyEvent.repeatCount
                when {
                    e.type == KeyEventType.KeyDown && repeat == 0 -> { down = true; held = false }
                    e.type == KeyEventType.KeyDown && down && !held && onHold != null -> { held = true; onHold() }
                    e.type == KeyEventType.KeyUp && down -> { down = false; if (!held) onClick() }
                }
                true
            }
            .clip(shape)
            .background(if (lit) Ink.Focus else background)
            .combinedClickable(onClickLabel = label, role = Role.Button, onLongClick = onHold, onClick = onClick),
        contentAlignment = align,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (lit) Ink.OnFocus else content, content = body)
    }
}

fun KeyEvent.isOk() = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

@Composable
fun Glyph(@DrawableRes id: Int, description: String?, size: Dp = 24.dp) =
    Icon(painterResource(id), description, Modifier.size(size))
