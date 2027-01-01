package app.steadycast.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.steadycast.player.AppConfig
import app.steadycast.player.AppModel
import app.steadycast.player.Multiview
import app.steadycast.player.PlayerController
import app.steadycast.player.Popup
import app.steadycast.player.Popup.Option
import app.steadycast.player.R
import app.steadycast.player.core.Channel
import app.steadycast.player.core.Groups

/** Two to four channels at once. The remote's focus picks which one you hear. */
@Composable
fun MultiviewScreen(model: AppModel) {
    val tv = LocalIsTv.current
    val tiles = model.multi.tiles
    if (!tv && !model.inPip) Immersive()
    val slots: List<PlayerController?> = tiles + if (tiles.size < Multiview.MOST) listOf(null) else emptyList()
    Column(Modifier.fillMaxSize().background(Color.Black).padding(6.dp), Arrangement.spacedBy(6.dp)) {
        slots.chunked(2).forEachIndexed { r, row ->
            Row(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                row.forEachIndexed { n, p ->
                    val i = r * 2 + n
                    key(p ?: "add") {
                        if (p == null) Tap({ model.pickChannel("Add a channel") { model.addTile(it) } }, Modifier.weight(1f).fillMaxHeight().then(if (tiles.isEmpty()) Modifier.autoFocus() else Modifier), Ink.Bar) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Glyph(R.drawable.ic_add, null, 34.dp)
                                Label("Add a channel", 16 to 20, weight = FontWeight.SemiBold)
                                Label("Each one uses another of your provider's streams.", 13 to 15)
                            }
                        } else Tile(model, i, p, Modifier.weight(1f).fillMaxHeight())
                    }
                }
                if (row.size == 1 && slots.size > 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Tile(model: AppModel, i: Int, p: PlayerController, modifier: Modifier) {
    val tv = LocalIsTv.current
    var focused by remember { mutableStateOf(false) }
    val heard = i == model.multi.active
    // The highlight is a border here, because Tap's solid color would cover the picture.
    Box(
        modifier.then(if (i == 0) Modifier.autoFocus() else Modifier)
            .onFocusChanged { if (it.isFocused && !focused && tv) model.multi.listenTo(i); focused = it.isFocused }
            .border(3.dp, if (if (tv) focused else heard) Ink.Focus else Color.Transparent, RoundedCornerShape(6.dp))
            .clickable(onClickLabel = "Options") { if (tv || heard) model.tileMenu(i, p) else model.multi.listenTo(i) }
            .padding(3.dp),
    ) {
        VideoSurface(model, Modifier.fillMaxSize(), controller = p, canRetry = false)
        p.channel?.let {
            Label(it.name, 13 to 16, Modifier.align(Alignment.BottomStart).padding(10.dp).background(Ink.Ground.copy(alpha = 0.75f), RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 5.dp), FontWeight.SemiBold, if (heard) Ink.Focus else Ink.Text, 1)
        }
    }
}

private fun AppModel.tileMenu(i: Int, p: PlayerController) {
    val c = p.channel ?: return
    popup = Popup.Choose(
        c.name,
        listOfNotNull(
            if (p.error != null) Option("Try again") { p.retry() } else null,
            Option("Watch full screen") { closeMultiview(c) },
            Option("Change channel") { pickChannel("Change channel") { addTile(it, instead = i) } },
            Option("Remove") { multi.remove(i) },
            Option("Close multiview") { closeMultiview() },
        ),
    )
}

/** Picks a channel in two steps, because one list of thousands is no use with a remote. */
fun AppModel.pickChannel(title: String, done: (Channel) -> Unit) {
    fun from(name: String, list: List<Channel>) = Option(name, if (list.size == 1) "1 channel" else "${list.size} channels") {
        popup = Popup.Choose(name, list.map { c -> Option(if (settings.showNumbers) "${c.number}  ${c.name}" else c.name) { done(c) } })
    }
    val all = channels.associateBy { it.key }
    val lists = listOf(
        "Favorites" to channels.filter { it.key in config.favorites },
        "Recent" to config.history.mapNotNull { all[it] },
    ) + config.customGroups.map { g -> g.name to g.channels.mapNotNull { all[it] } } +
        inGroupOrder(AppConfig.GROUPS, shown.groupBy { Groups.key(it) }.values.toList()) { it[0].category }.map { groupName(it[0].category).ifBlank { "Other channels" } to it }
    popup = Popup.Choose(title, lists.filter { it.second.isNotEmpty() }.map { (n, l) -> from(n, l) })
}
