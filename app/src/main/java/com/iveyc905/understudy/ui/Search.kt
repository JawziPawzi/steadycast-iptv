package com.iveyc905.understudy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.iveyc905.understudy.AppModel
import com.iveyc905.understudy.Screen
import com.iveyc905.understudy.core.GuideLayout

@Composable
fun SearchScreen(model: AppModel) {
    var text by remember { mutableStateOf("") }
    val q = text.trim()
    val list = remember(q, model.shown, model.now / 60_000) {
        if (q.isEmpty()) emptyList()
        else model.shown.filter { c ->
            c.name.contains(q, true) || model.epg[c.key]?.let { GuideLayout.current(it, model.now) }?.title?.contains(q, true) == true
        }.take(200)
    }
    Column(Modifier.fillMaxSize().padding(start = 40.dp, end = 48.dp, top = 36.dp), Arrangement.spacedBy(14.dp)) {
        Label("Search", 32 to 40, weight = FontWeight.SemiBold)
        Field(text, { text = it }, "Channel or program", Modifier.fillMaxWidth().autoFocus())
        Label(
            when {
                q.isEmpty() -> "Finds channels by name, and programs on now for channels whose guide has loaded."
                list.isEmpty() -> "Nothing matches that."
                else -> if (list.size == 1) "1 match" else "${list.size} matches"
            }, 15 to 18, color = Ink.Muted,
        )
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 28.dp)) {
            items(list, key = { it.key }) { c ->
                LoadEpg(model, c)
                val go = { model.play(c) { model.screen = Screen.PLAYER } }
                PhoneRow(model, c, c.key == model.player.channel?.key, open = go)
            }
        }
    }
}
