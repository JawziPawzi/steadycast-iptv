package app.steadycast.player.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.steadycast.player.AppModel
import app.steadycast.player.EditTarget
import app.steadycast.player.R
import app.steadycast.player.Screen
import app.steadycast.player.core.ClockStyle
import app.steadycast.player.core.FilmKind

@Composable
fun AppRoot(model: AppModel, tv: Boolean) {
    val base = LocalDensity.current
    // TVs report different sizes for the same picture. Lay every TV out as 1280 wide.
    val density = if (tv) Density(LocalContext.current.resources.displayMetrics.widthPixels / 1280f, 1f) else base
    CompositionLocalProvider(LocalDensity provides density) {
        AppTheme(tv) {
            LaunchedEffect(model.settings) {
                Ink.use(model.settings)
                clockPattern = when (model.settings.clock) {
                    ClockStyle.SYSTEM -> null
                    ClockStyle.TWELVE -> "h:mm a"
                    ClockStyle.TWENTY_FOUR -> "HH:mm"
                }
            }
            val activity = LocalContext.current as? Activity
            var leaving by remember { mutableLongStateOf(0L) }
            AskNotifications(model, tv)
            BackHandler(model.screen != Screen.LIVE || (tv && model.settings.confirmExit)) {
                val t = System.currentTimeMillis()
                when {
                    model.screen != Screen.LIVE -> model.back()
                    t - leaving < 3_000 -> activity?.finish()
                    else -> { leaving = t; model.say("Press Back again to exit.") }
                }
            }
            Box(Modifier.fillMaxSize().background(Ink.Ground)) {
                when {
                    !model.ready -> Unit
                    model.screen == Screen.PLAYER -> FullPlayer(model)
                    model.screen == Screen.MULTIVIEW -> MultiviewScreen(model)
                    model.screen == Screen.DETAILS -> Box(Modifier.fillMaxSize().safe(tv)) { FilmDetailsScreen(model) }
                    model.screen == Screen.EDIT -> Box(Modifier.fillMaxSize().safe(tv)) { EditScreen(model) }
                    tv -> {
                        val menu = remember { FocusRequester() }
                        CompositionLocalProvider(LocalMenu provides menu) {
                            Row(Modifier.fillMaxSize()) {
                                Rail(model, menu)
                                Page(model)
                            }
                        }
                    }
                    else -> Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).statusBarsPadding()) { Page(model) }
                        Tabs(model)
                    }
                }
                if (!model.inPip) {
                    model.flash?.let { NoticeBar(it, Modifier.align(Alignment.BottomCenter).padding(bottom = if (tv) 48.dp else 110.dp)) }
                    PopupHost(model)
                }
            }
        }
    }
}

/** Recording shows a notification while it runs, and phones ask before allowing those. */
@Composable
private fun AskNotifications(model: AppModel, tv: Boolean) {
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(model.askNotifications) {
        if (!model.askNotifications) return@LaunchedEffect
        if (!tv && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        model.askNotifications = false
    }
}

private fun Modifier.safe(tv: Boolean) = if (tv) this else this.statusBarsPadding().navigationBarsPadding().imePadding()

@Composable
private fun Page(model: AppModel) = when {
    model.config.sources.isEmpty() && model.screen != Screen.SETTINGS && model.screen != Screen.RECORDINGS -> Welcome(model)
    model.screen == Screen.MOVIES -> androidx.compose.runtime.key(Screen.MOVIES) { FilmsScreen(model, FilmKind.MOVIE) }
    model.screen == Screen.SERIES -> androidx.compose.runtime.key(Screen.SERIES) { FilmsScreen(model, FilmKind.SERIES) }
    model.screen == Screen.RECORDINGS -> RecordingsScreen(model)
    model.screen == Screen.SERVERS -> ServersScreen(model)
    model.screen == Screen.GROUPS -> GroupsScreen(model)
    model.screen == Screen.SETTINGS -> SettingsScreen(model)
    model.screen == Screen.SEARCH -> SearchScreen(model)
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
private fun Rail(model: AppModel, menu: FocusRequester) {
    val live = model.screen == Screen.LIVE || model.screen == Screen.GROUPS
    DisposableEffect(Unit) { onDispose { model.inMenu = false } }
    Column(
        Modifier.onFocusChanged { model.inMenu = it.hasFocus }.width(96.dp).fillMaxHeight().background(Ink.Bar).padding(vertical = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RailItem(R.drawable.ic_search, "Search", model.screen == Screen.SEARCH) { model.screen = Screen.SEARCH }
        RailItem(R.drawable.ic_tv, "TV guide", live && !model.favoritesOnly, Modifier.focusRequester(menu)) { model.showAll(); model.screen = Screen.LIVE }
        RailItem(R.drawable.ic_star, "Favorites", live && model.favoritesOnly) { model.showAll(); model.favoritesOnly = true; model.screen = Screen.LIVE }
        RailItem(R.drawable.ic_movie, "Movies", model.screen == Screen.MOVIES) { model.screen = Screen.MOVIES }
        RailItem(R.drawable.ic_series, "Series", model.screen == Screen.SERIES) { model.screen = Screen.SERIES }
        RailItem(R.drawable.ic_record, "Recordings", model.screen == Screen.RECORDINGS) { model.screen = Screen.RECORDINGS }
        Spacer(Modifier.weight(1f))
        RailItem(R.drawable.ic_servers, "Servers", model.screen == Screen.SERVERS) { model.openServers() }
        RailItem(R.drawable.ic_settings, "Settings", model.screen == Screen.SETTINGS) { model.openSettings() }
    }
}

@Composable
private fun RailItem(icon: Int, name: String, on: Boolean, modifier: Modifier = Modifier, click: () -> Unit) =
    Tap(click, modifier.size(56.dp), if (on) Ink.Raised else Ink.Bar, if (on) Ink.Text else Ink.Muted) { Glyph(icon, name, 26.dp) }

@Composable
private fun Tabs(model: AppModel) {
    val live = model.screen == Screen.LIVE || model.screen == Screen.GROUPS
    Row(Modifier.fillMaxWidth().background(Ink.Bar).navigationBarsPadding().height(72.dp)) {
        Tab(R.drawable.ic_tv, "Live", live, Modifier.weight(1f)) { model.showAll(); model.screen = Screen.LIVE }
        Tab(R.drawable.ic_movie, "Movies", model.screen == Screen.MOVIES, Modifier.weight(1f)) { model.screen = Screen.MOVIES }
        Tab(R.drawable.ic_series, "Series", model.screen == Screen.SERIES, Modifier.weight(1f)) { model.screen = Screen.SERIES }
        Tab(R.drawable.ic_record, "Recordings", model.screen == Screen.RECORDINGS, Modifier.weight(1f)) { model.screen = Screen.RECORDINGS }
        Tab(R.drawable.ic_settings, "Settings", model.screen == Screen.SETTINGS || model.screen == Screen.SERVERS, Modifier.weight(1f)) { model.openSettings() }
    }
}

@Composable
private fun Tab(icon: Int, name: String, on: Boolean, modifier: Modifier, click: () -> Unit) =
    Tap(click, modifier.fillMaxHeight(), content = if (on) Ink.Focus else Ink.Muted) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Glyph(icon, null)
            Label(name, 12 to 13, lines = 1)
        }
    }
