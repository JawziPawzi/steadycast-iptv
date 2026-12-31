package com.iveyc905.understudy.ui

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.iveyc905.understudy.AppModel
import com.iveyc905.understudy.Popup
import com.iveyc905.understudy.Popup.Option
import com.iveyc905.understudy.R
import com.iveyc905.understudy.Recordings
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.Programme
import com.iveyc905.understudy.core.Recording
import com.iveyc905.understudy.core.RecordingState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RecordingsScreen(model: AppModel) {
    val tv = LocalIsTv.current
    val context = LocalContext.current
    val all = Recordings.list
    val now = all.filter { it.state == RecordingState.RECORDING }
    val next = all.filter { it.state == RecordingState.SCHEDULED }
    val done = all.filter { it.state == RecordingState.DONE || it.state == RecordingState.FAILED }.sortedByDescending { it.start }
    val ordered = now + next + done
    val placed = remember { mutableStateOf(false) }
    val room = remember(all.size, model.settings.recordTo) {
        val places = Recordings.places(context)
        val (name, folder) = places.getOrNull(model.settings.recordTo) ?: places.first()
        "Saved to: $name, ${Formatter.formatShortFileSize(context, folder.usableSpace)} free"
    }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (tv) 40.dp else 20.dp, vertical = if (tv) 36.dp else 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("Recordings", 32 to 40, weight = FontWeight.SemiBold)
                Label(room, 16 to 19, color = Ink.Muted)
                if (ordered.isEmpty()) {
                    Label("Nothing recorded yet. Hold a channel or program in the guide, then choose Record.", 16 to 19)
                    Action("Go to the guide", Modifier.autoFocus()) { model.back() }
                }
            }
        }
        itemsIndexed(ordered, key = { _, r -> r.id }) { i, r ->
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val heading = when (i) { 0 -> if (now.isNotEmpty()) "Recording now" else if (next.isNotEmpty()) "Coming up" else "Finished"; now.size -> if (next.isNotEmpty()) "Coming up" else "Finished"; now.size + next.size -> "Finished"; else -> null }
                heading?.let { Label(it, 17 to 21, Modifier.padding(top = 10.dp), FontWeight.SemiBold) }
                RecordingRow(model, r, if (i == 0) Modifier.autoFocus(placed) else Modifier)
            }
        }
    }
}

@Composable
private fun RecordingRow(model: AppModel, r: Recording, modifier: Modifier) {
    val context = LocalContext.current
    val finished = r.state == RecordingState.DONE
    val p = model.config.progress["recording|" + r.id]
    Tap(
        { if (finished) model.play(r) else model.recordingMenu(r) },
        modifier.widthIn(max = 1_000.dp).fillMaxWidth().heightIn(min = 76.dp), Ink.Card, align = Alignment.CenterStart, onHold = { model.recordingMenu(r) },
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            if (r.state == RecordingState.RECORDING) Glyph(R.drawable.ic_record, "Recording", 26.dp)
            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                Label(r.title.ifBlank { r.channelName }, 17 to 20, weight = FontWeight.SemiBold, lines = 1)
                Label("${r.channelName}, ${whenText(r.start)} to ${clock(r.stop)}", 14 to 16, lines = 1)
                if (r.note.isNotEmpty()) Label(r.note, 14 to 16)
                if (p?.started == true) Box(Modifier.widthIn(max = 220.dp).fillMaxWidth().height(4.dp).background(Ink.Raised)) { Box(Modifier.fillMaxWidth(p.part).height(4.dp).background(Ink.Good)) }
            }
            Label(
                when (r.state) {
                    RecordingState.SCHEDULED -> "Scheduled"
                    RecordingState.FAILED -> "Failed"
                    else -> Formatter.formatShortFileSize(context, r.bytes)
                }, 14 to 17, weight = FontWeight.SemiBold,
            )
        }
    }
}

private fun whenText(t: Long) = SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(t)) + ", " + clock(t)

fun AppModel.recordingMenu(r: Recording) {
    val playable = Recordings.playable(r)
    val active = r.state == RecordingState.RECORDING
    popup = Popup.Choose(
        r.title.ifBlank { r.channelName },
        listOfNotNull(
            if (playable) Option(if (active) "Watch what's recorded so far" else "Play") { play(r) } else null,
            if (active) Option("Stop recording", "Keeps what's recorded so far") { stopRecording(r) } else null,
            if (r.state == RecordingState.SCHEDULED) Option("Cancel recording") { removeRecording(r) }
            else Option("Delete", "Removes the file from this device") {
                popup = Popup.Choose("Delete this recording?", listOf(Option("Keep it") {}, Option("Delete") { removeRecording(r) }), "This can't be undone.")
            },
        ),
        r.note,
    )
}

/** Choices for recording [c]. With [p], offers that program first. */
fun AppModel.recordMenu(c: Channel, p: Programme? = null) {
    recordingOn(c)?.let { r ->
        popup = Popup.Choose("${c.name} is recording", listOf(Option("Stop recording", "Keeps what's recorded so far") { stopRecording(r) }, Option("Keep recording") {}))
        return
    }
    val t = System.currentTimeMillis()
    if (p != null && p.start > t) return record(c, p.title, p.start, p.stop, padded = true)
    popup = Popup.Choose(
        "Record ${c.name}",
        listOfNotNull(p?.takeIf { it.stop > t }?.let { x -> Option("Until this program ends", "${x.title}, until ${clock(x.stop)}") { record(c, x.title, t, x.stop, padded = true) } }) +
            listOf(30, 60, 120, 180, 240).map { m -> Option("For ${length(m * 60)}") { record(c, p?.title.orEmpty(), t, t + m * 60_000L, padded = false) } },
        "Recording carries on if you change channel or close the app. It uses one of your provider's streams.",
    )
}
