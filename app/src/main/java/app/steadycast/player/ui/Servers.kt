package app.steadycast.player.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.steadycast.player.AppModel
import app.steadycast.player.EditTarget
import app.steadycast.player.Popup
import app.steadycast.player.Screen
import app.steadycast.player.core.Endpoint
import app.steadycast.player.core.EndpointStatus
import app.steadycast.player.core.Health
import app.steadycast.player.core.Source
import app.steadycast.player.core.SourceKind
import app.steadycast.player.core.StreamFormat
import app.steadycast.player.core.UrlCheck
import app.steadycast.player.core.checkServerUrl
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text, secret: Boolean = false,
) = OutlinedTextField(
    value, onChange, modifier, textStyle = LocalTextStyle.current, label = { Label(label, 14 to 16) }, singleLine = true,
    shape = RoundedCornerShape(12.dp),
    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboard, imeAction = ImeAction.Next),
)

@Composable
fun Action(text: String, modifier: Modifier = Modifier, main: Boolean = false, click: () -> Unit) =
    Tap(click, modifier.heightIn(min = 52.dp), if (main) Ink.Focus else Ink.Raised, if (main) Ink.OnFocus else Ink.Text) {
        Label(text, 16 to 19, Modifier.padding(horizontal = 18.dp), FontWeight.SemiBold, lines = 1)
    }

@Composable
private fun Toggle(text: String, on: Boolean, modifier: Modifier = Modifier, change: (Boolean) -> Unit) =
    Tap({ change(!on) }, modifier.fillMaxWidth().heightIn(min = 56.dp), Ink.Card, align = Alignment.CenterStart) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Label(text, 16 to 18, Modifier.weight(1f))
            Label(if (on) "On" else "Off", 16 to 18, weight = FontWeight.SemiBold)
        }
    }

@Composable
private fun Pick(text: String, value: String, click: () -> Unit) =
    Tap(click, Modifier.fillMaxWidth().heightIn(min = 56.dp), Ink.Card, align = Alignment.CenterStart) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Label(text, 16 to 18, Modifier.weight(1f))
            Label(value, 16 to 18, weight = FontWeight.SemiBold)
        }
    }

private fun hostOf(url: String) =
    if (url.startsWith("file:")) "Saved on this device" else runCatching { java.net.URI(url).host }.getOrNull() ?: "Unknown address"

private fun expiryText(t: Long) =
    (if (t <= System.currentTimeMillis()) "Expired " else "Expires ") + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(t))

private fun describe(s: EndpointStatus, active: Boolean): Pair<String, Color> = when {
    s.expired -> "Expired" to Ink.Bad
    s.health == Health.REJECTED -> "Login not accepted" to Ink.Bad
    s.health == Health.DOWN -> "Not responding" to Ink.Bad
    active -> "In use" to Ink.Focus
    s.health == Health.READY -> "Ready" to Ink.Good
    else -> "Not checked yet" to Ink.Muted
}

@Composable
fun ServersScreen(model: AppModel) {
    val tv = LocalIsTv.current
    var selected by remember { mutableStateOf<Pair<String, String>?>(null) }
    val source = model.source(selected?.first)
    val endpoint = source?.endpoints?.firstOrNull { it.id == selected?.second }
    Row(
        Modifier.fillMaxSize().padding(horizontal = if (tv) 40.dp else 20.dp),
        Arrangement.spacedBy(40.dp),
    ) {
        Column(
            Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = if (tv) 36.dp else 24.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Label("Servers", 32 to 40, weight = FontWeight.SemiBold)
            Label("Tried from top to bottom. If one stops responding, the next takes over.", 16 to 19, color = Ink.Muted)
            model.problem?.let { NoticeBar(it) }
            model.config.sources.forEach { s ->
                Label(s.name, 17 to 21, Modifier.padding(top = 10.dp), FontWeight.SemiBold)
                model.expiryWarning(s)?.let { NoticeBar(it) }
                model.guideProblems[s.id]?.let { NoticeBar(it) }
                s.endpoints.forEachIndexed { i, e ->
                    val on = selected == (s.id to e.id)
                    val pick = { selected = s.id to e.id }
                    ServerRow(model, s, i + 1, e, { selected = if (on && !tv) null else s.id to e.id }, if (tv) pick else ({}))
                    if (on && !tv) Actions(model, s, e)
                }
                if (s.endpoints.size > 1) {
                    Toggle("Return to ${s.endpoints[0].name} when it recovers", s.returnToPrimary) { model.saveSource(s.copy(returnToPrimary = it)) }
                }
                if (s.kind == SourceKind.XTREAM) Pick("Stream format", s.output.label) {
                    model.popup = Popup.Choose("Stream format", StreamFormat.entries.map { f -> Popup.Option(f.label, selected = f == s.output) { model.saveSource(s.copy(output = f)) } }, "Try another one if channels won't start.")
                }
                Pick("Shift guide times", shiftText(s.guideShiftMinutes)) { model.chooseShift(s.guideShiftMinutes) { model.saveSource(s.copy(guideShiftMinutes = it)) } }
                Action("Add a backup to ${s.name}") { model.editTarget = EditTarget(s.id); model.screen = Screen.EDIT }
            }
            Action("Add another source", Modifier.padding(top = 14.dp)) { model.editTarget = EditTarget(); model.screen = Screen.EDIT }
        }
        if (tv && source != null && endpoint != null) Column(
            Modifier.padding(vertical = 36.dp).width(340.dp).background(Ink.Panel, RoundedCornerShape(18.dp)).padding(24.dp),
            Arrangement.spacedBy(14.dp),
        ) {
            Label(endpoint.name, 20 to 26, weight = FontWeight.SemiBold, lines = 1)
            Actions(model, source, endpoint)
        }
    }
}

@Composable
private fun ServerRow(model: AppModel, s: Source, n: Int, e: Endpoint, click: () -> Unit, onFocus: () -> Unit) {
    val (text, color) = describe(model.statuses[e.id] ?: EndpointStatus(), e.id in model.activeIds)
    Tap(click, Modifier.fillMaxWidth().heightIn(min = 76.dp), Ink.Card, align = Alignment.CenterStart, onFocus = onFocus) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Label("$n", 17 to 21, weight = FontWeight.SemiBold)
            Column(Modifier.weight(1f)) {
                Label(e.name, 17 to 20, weight = FontWeight.SemiBold, lines = 1)
                Label(hostOf(e.url), 14 to 16, lines = 1)
                model.expires(s, e)?.let { Label(expiryText(it), 14 to 16, lines = 1) }
            }
            // On the amber focus color the status tint would be unreadable, so it sits in its own pill.
            Label(text, 14 to 16, Modifier.background(Ink.Ground, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 5.dp), FontWeight.SemiBold, color, 1)
        }
    }
}

@Composable
private fun Actions(model: AppModel, s: Source, e: Endpoint) {
    var sure by remember(e.id) { mutableStateOf(false) }
    val st = model.statuses[e.id] ?: EndpointStatus()
    val facts = listOfNotNull(
        model.expires(s, e)?.let { expiryText(it) },
        st.latencyMs?.let { "Responded in $it ms" },
        st.maxConnections?.let { "${st.activeConnections ?: 0} of $it streams in use" },
        st.checkedAt.takeIf { it > 0 }?.let { "Checked at ${clock(it)}" },
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        facts.forEach { Label(it, 14 to 17, color = Ink.Muted) }
        Action("Test now", Modifier.fillMaxWidth()) { model.test(s, e) }
        if (s.endpoints.firstOrNull()?.id != e.id) Action("Move up", Modifier.fillMaxWidth()) { model.moveUp(s, e) }
        Action("Edit", Modifier.fillMaxWidth()) { model.editTarget = EditTarget(s.id, e.id); model.screen = Screen.EDIT }
        Action(if (sure) "Press again to remove" else "Remove", Modifier.fillMaxWidth()) { if (sure) model.remove(s, e) else sure = true }
    }
}

private enum class Entry(val label: String) { XTREAM("Xtream login"), LINK("M3U link"), FILE("M3U file") }

@Composable
fun EditScreen(model: AppModel) {
    val target = model.editTarget
    val source = remember(target) { model.source(target.sourceId) }
    val old = remember(target) { source?.endpoints?.firstOrNull { it.id == target.endpointId } }
    // The first server's login doubles as the source login, so editing it edits both.
    val primary = source == null || (old != null && source.endpoints.first().id == old.id)
    val scope = rememberCoroutineScope()

    var entry by remember(target) {
        mutableStateOf(if (source?.kind == SourceKind.M3U) (if (old?.url?.startsWith("file:") == true) Entry.FILE else Entry.LINK) else Entry.XTREAM)
    }
    var sourceName by remember(target) { mutableStateOf(source?.name ?: "Home TV") }
    var name by remember(target) { mutableStateOf(old?.name ?: if (source == null) "Primary" else "Backup ${source.endpoints.size}") }
    var url by remember(target) { mutableStateOf(old?.url.orEmpty()) }
    var shared by remember(target) { mutableStateOf(old?.hasOwnLogin != true) }
    var user by remember(target) { mutableStateOf(if (primary) old?.username?.ifBlank { null } ?: source?.username.orEmpty() else old?.username.orEmpty()) }
    var pass by remember(target) { mutableStateOf(if (primary) old?.password?.ifBlank { null } ?: source?.password.orEmpty() else old?.password.orEmpty()) }
    var epg by remember(target) { mutableStateOf(source?.epgUrl.orEmpty()) }
    var message by remember(target) { mutableStateOf<String?>(null) }
    var busy by remember(target) { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val saved = model.importPlaylist(uri)
            if (saved == null) message = "That file couldn't be opened." else { url = saved; message = "File added." }
        }
    }

    val kind = if (entry == Entry.XTREAM) SourceKind.XTREAM else SourceKind.M3U
    val needsLogin = kind == SourceKind.XTREAM && (primary || !shared)

    /** Turns the form into what would be saved, or sets [message] and returns null. */
    fun build(): Pair<Source, Endpoint>? {
        val address = if (entry == Entry.FILE) {
            if (!url.startsWith("file:")) { message = "Choose a playlist file."; return null }
            url
        } else when (val c = checkServerUrl(url, kind)) {
            is UrlCheck.Bad -> { message = c.message; return null }
            is UrlCheck.Ok -> c.url
        }
        if (needsLogin && (user.isBlank() || pass.isBlank())) { message = "Enter the username and password."; return null }
        if (epg.isNotBlank()) {
            val g = checkServerUrl(epg, SourceKind.M3U)
            if (g is UrlCheck.Bad) { message = "Guide link: ${g.message}"; return null }
        }
        val e = Endpoint(
            old?.id ?: UUID.randomUUID().toString(), name.trim().ifEmpty { "Server" }, address,
            if (!primary && needsLogin) user.trim() else "", if (!primary && needsLogin) pass else "",
        )
        val base = source ?: Source(id = UUID.randomUUID().toString(), kind = kind)
        val list = if (old == null) base.endpoints + e else base.endpoints.map { if (it.id == e.id) e else it }
        // Moving a server up can put one with its own login first; keep the others on the login they had.
        val changedOwner = primary && old?.hasOwnLogin == true
        val kept = if (!changedOwner) list else list.map {
            if (it.id == e.id || it.hasOwnLogin) it else it.copy(username = base.username, password = base.password)
        }
        val next = base.copy(
            name = sourceName.trim().ifEmpty { "Home TV" }, epgUrl = epg.trim(), endpoints = kept,
            username = if (primary && needsLogin) user.trim() else base.username,
            password = if (primary && needsLogin) pass else base.password,
        )
        return next to e
    }

    val tv = LocalIsTv.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (tv) 48.dp else 20.dp, vertical = if (tv) 36.dp else 20.dp),
        Arrangement.spacedBy(14.dp),
        if (tv) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        val wide = Modifier.widthIn(max = 640.dp).fillMaxWidth()
        val title = when {
            old != null -> "Edit ${old.name}"
            source != null -> "Add a backup to ${source.name}"
            else -> "Add a server"
        }
        Label(title, 28 to 36, wide, FontWeight.SemiBold)
        if (source == null || kind == SourceKind.M3U) Row(wide, Arrangement.spacedBy(8.dp)) {
            Entry.entries.filter { source == null || it != Entry.XTREAM }.forEachIndexed { i, x ->
                Tap(
                    { entry = x; message = null; if (url.startsWith("file:") != (x == Entry.FILE)) url = "" },
                    Modifier.weight(1f).height(48.dp).then(if (i == 0) Modifier.autoFocus() else Modifier),
                    if (entry == x) Ink.Text else Ink.Card, if (entry == x) Ink.OnFocus else Ink.Text,
                ) { Label(x.label, 15 to 18, weight = FontWeight.SemiBold, lines = 1) }
            }
        }
        if (primary) Field(sourceName, { sourceName = it }, "Source name", wide)
        Field(name, { name = it }, "Server name", wide)
        if (entry == Entry.FILE) Action(if (url.startsWith("file:")) "Choose a different file" else "Choose a file", wide) {
            try {
                picker.launch(arrayOf("*/*"))
            } catch (e: ActivityNotFoundException) {
                message = "This device has no file picker. Use an M3U link instead."
            }
        } else Field(url, { url = it }, if (kind == SourceKind.XTREAM) "Server URL, for example http://server.example.com:8080" else "Playlist link", wide, KeyboardType.Uri)
        if (kind == SourceKind.XTREAM && !primary) Toggle("Use the ${source!!.name} login", shared, wide) { shared = it }
        if (needsLogin) {
            Field(user, { user = it }, "Username", wide)
            Field(pass, { pass = it }, "Password", wide, KeyboardType.Password, secret = true)
        }
        if (primary) Field(epg, { epg = it }, "Guide (XMLTV) link, optional", wide, KeyboardType.Uri)
        if (entry != Entry.FILE && url.trim().startsWith("http://", true)) {
            Label("This address isn't encrypted, so your login and viewing can be seen on the network. Use https:// if your provider offers it.", 14 to 17, wide, color = Ink.Muted)
        }
        message?.let { Label(it, 15 to 18, wide, FontWeight.Medium) }
        Row(wide, Arrangement.spacedBy(10.dp)) {
            Action(if (busy) "Testing" else "Test connection", Modifier.weight(1f)) {
                val b = if (busy) null else build()
                if (b != null) scope.launch {
                    busy = true
                    message = "Testing the connection."
                    val s = model.tryOut(b.first, b.second)
                    message = when (s.health) {
                        Health.READY -> "Connected in ${s.latencyMs} ms."
                        Health.REJECTED -> "The server answered but didn't accept that login."
                        else -> "The server didn't respond. Check the address and port."
                    }
                    busy = false
                }
            }
            Action("Save", Modifier.weight(1f), main = true) {
                build()?.let { model.saveSource(it.first); model.screen = Screen.SERVERS }
            }
        }
    }
}
