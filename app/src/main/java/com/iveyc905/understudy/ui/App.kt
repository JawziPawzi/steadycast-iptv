package com.iveyc905.understudy.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.iveyc905.understudy.AppModel
import com.iveyc905.understudy.EditTarget
import com.iveyc905.understudy.R
import com.iveyc905.understudy.Screen

@Composable
fun AppRoot(model: AppModel, tv: Boolean) {
    val base = LocalDensity.current
    // TVs report different sizes for the same picture. Lay every TV out as 1280 wide.
    val density = if (tv) Density(LocalContext.current.resources.displayMetrics.widthPixels / 1280f, 1f) else base
    CompositionLocalProvider(LocalDensity provides density) {
        AppTheme(tv) {
            BackHandler(model.screen != Screen.LIVE) {
                model.screen = if (model.screen == Screen.EDIT && model.config.sources.isNotEmpty()) Screen.SERVERS else Screen.LIVE
            }
            Box(Modifier.fillMaxSize().background(Ink.Ground)) {
                when {
                    !model.ready -> Unit
                    model.screen == Screen.PLAYER -> FullPlayer(model)
                    model.screen == Screen.EDIT -> Box(Modifier.fillMaxSize().safe(tv)) { EditScreen(model) }
                    tv -> Row(Modifier.fillMaxSize()) {
                        Rail(model)
                        Page(model)
                    }
                    else -> Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).statusBarsPadding()) { Page(model) }
                        Tabs(model)
                    }
                }
            }
        }
    }
}

private fun Modifier.safe(tv: Boolean) = if (tv) this else this.statusBarsPadding().navigationBarsPadding().imePadding()

@Composable
private fun Page(model: AppModel) = when {
    model.config.sources.isEmpty() -> Welcome(model)
    model.screen == Screen.SERVERS -> ServersScreen(model)
    model.screen == Screen.GROUPS -> GroupsScreen(model)
    LocalIsTv.current -> TvLive(model)
    else -> PhoneLive(model)
}

@Composable
private fun Welcome(model: AppModel) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Label("Add your first server", 28 to 40, weight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        Label("Use the Xtream login or M3U playlist from your provider. You can add backups for it afterwards.", 16 to 20, Modifier.width(460.dp), color = Ink.Muted)
        model.problem?.let { Label(it, 15 to 18, color = Ink.Bad) }
        Tap({ model.editTarget = EditTarget(); model.screen = Screen.EDIT }, Modifier.width(240.dp).height(56.dp).autoFocus(), Ink.Raised) {
            Label("Add a server", 17 to 20, weight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        }
    }
}

@Composable
private fun Rail(model: AppModel) {
    val live = model.screen == Screen.LIVE || model.screen == Screen.GROUPS
    Column(
        Modifier.width(96.dp).fillMaxHeight().background(Ink.Bar).padding(vertical = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RailItem(R.drawable.ic_tv, "Live TV", live && !model.favoritesOnly) { model.favoritesOnly = false; model.screen = Screen.LIVE }
        RailItem(R.drawable.ic_star, "Favorites", live && model.favoritesOnly) { model.favoritesOnly = true; model.screen = Screen.LIVE }
        Spacer(Modifier.weight(1f))
        RailItem(R.drawable.ic_servers, "Servers", model.screen == Screen.SERVERS) { model.screen = Screen.SERVERS }
    }
}

@Composable
private fun RailItem(icon: Int, name: String, on: Boolean, click: () -> Unit) =
    Tap(click, Modifier.size(56.dp), if (on) Ink.Raised else Ink.Bar, if (on) Ink.Text else Ink.Muted) { Glyph(icon, name, 26.dp) }

@Composable
private fun Tabs(model: AppModel) {
    val live = model.screen == Screen.LIVE || model.screen == Screen.GROUPS
    Row(Modifier.fillMaxWidth().background(Ink.Bar).navigationBarsPadding().height(72.dp)) {
        Tab(R.drawable.ic_tv, "Live", live && !model.favoritesOnly, Modifier.weight(1f)) { model.favoritesOnly = false; model.screen = Screen.LIVE }
        Tab(R.drawable.ic_star, "Favorites", live && model.favoritesOnly, Modifier.weight(1f)) { model.favoritesOnly = true; model.screen = Screen.LIVE }
        Tab(R.drawable.ic_servers, "Servers", model.screen == Screen.SERVERS, Modifier.weight(1f)) { model.screen = Screen.SERVERS }
    }
}

@Composable
private fun Tab(icon: Int, name: String, on: Boolean, modifier: Modifier, click: () -> Unit) =
    Tap(click, modifier.fillMaxHeight(), content = if (on) Ink.Focus else Ink.Muted) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Glyph(icon, null)
            Label(name, 13 to 13)
        }
    }
