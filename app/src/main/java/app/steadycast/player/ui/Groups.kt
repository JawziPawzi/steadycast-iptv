package app.steadycast.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.steadycast.player.AppConfig
import app.steadycast.player.AppModel
import app.steadycast.player.R
import app.steadycast.player.Screen
import app.steadycast.player.core.Group
import app.steadycast.player.core.Groups

/** Chooses which of the provider's channel groups appear in the guide. */
@Composable
fun GroupsScreen(model: AppModel) {
    val tv = LocalIsTv.current
    var find by remember { mutableStateOf("") }
    val placed = remember { mutableStateOf(false) }
    val all = remember(model.channels, model.config.groupOrders) { model.inGroupOrder(AppConfig.GROUPS, Groups.of(model.channels)) { it.name } }
    val list = remember(all, find) { all.filter { it.name.contains(find.trim(), true) || model.nameOf(it).contains(find.trim(), true) } }
    val hidden = model.config.hiddenGroups
    val filtered = find.isNotBlank()
    Column(
        Modifier.fillMaxSize().padding(horizontal = if (tv) 40.dp else 20.dp).padding(top = if (tv) 36.dp else 24.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        val wide = Modifier.widthIn(max = 860.dp).fillMaxWidth()
        Label("Groups", 32 to 40, weight = FontWeight.SemiBold)
        Label("${all.count { it.key !in hidden }} of ${all.size} shown. Hidden groups stay out of the guide, search and channel up/down. Hold OK on a group to move or lock it.", 16 to 19, wide, color = Ink.Muted)
        Field(find, { find = it }, "Find a group", wide)
        Row(wide, Arrangement.spacedBy(10.dp)) {
            Action(if (filtered) "Hide these" else "Hide all", Modifier.weight(1f)) { model.setHidden(list.map { it.key }, true) }
            Action(if (filtered) "Show these" else "Show all", Modifier.weight(1f)) { model.setHidden(list.map { it.key }, false) }
            Action("Done", Modifier.weight(1f), main = true) { model.screen = Screen.LIVE }
        }
        if (list.isEmpty()) Label(if (filtered) "No groups match that name." else "No groups yet. They appear once channels load.", 16 to 19, color = Ink.Muted)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
            itemsIndexed(list, key = { _, g -> g.key }) { i, g ->
                val off = g.key in hidden
                Tap(
                    // Not [off], which is out of date until the screen redraws.
                    { model.setHidden(listOf(g.key), g.key !in model.config.hiddenGroups) },
                    wide.heightIn(min = 60.dp).then(if (i == 0) Modifier.autoFocus(placed) else Modifier),
                    Ink.Card, if (off) Ink.Muted else Ink.Text, align = Alignment.CenterStart, label = if (off) "Show" else "Hide",
                    onHold = { model.groupMenu(g) },
                ) {
                    Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Label(model.nameOf(g), 17 to 20, weight = FontWeight.SemiBold, lines = 1)
                            val count = if (g.count == 1) "1 channel" else "${g.count} channels"
                            val from = if (model.config.sources.size > 1) model.source(g.sourceId)?.name?.let { ", $it" }.orEmpty() else ""
                            Label(count + from, 14 to 16, lines = 1)
                        }
                        if (g.key in model.config.lockedGroups) Glyph(R.drawable.ic_lock, "Locked", 20.dp)
                        Label(if (off) "Hidden" else "Shown", 15 to 18, weight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

private fun AppModel.nameOf(g: Group) = groupName(g.name).ifBlank { "No group" }
