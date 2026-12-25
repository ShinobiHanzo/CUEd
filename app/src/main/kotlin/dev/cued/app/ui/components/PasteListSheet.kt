package dev.cued.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.cued.app.ui.theme.Muted
import dev.cued.core.download.SongList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Many songs in one go: paste a list, see how every line was read, then queue.
 * [text] is held by the caller so closing the sheet by accident loses nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasteListSheet(text: String, onTextChange: (String) -> Unit, onDownload: (List<SongList.Entry>, String?) -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var titleFirst by remember { mutableStateOf(false) }
    var playlist by remember { mutableStateOf("") }
    val list by produceState(SongList.Parsed(emptyList(), emptyList(), 0), text, titleFirst) {
        value = withContext(Dispatchers.Default) { SongList.parse(text, titleFirst) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding().padding(horizontal = 24.dp)) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                item {
                    Text("Paste a list", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("One song per line, as Artist - Title or a link to the song. Numbers in front are fine.", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
                    OutlinedTextField(
                        value = text, onValueChange = onTextChange, minLines = 4, maxLines = 8,
                        placeholder = { Text("Daft Punk - One More Time\nZero 7 - Passing By") },
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = playlist, onValueChange = { playlist = it }, singleLine = true,
                        label = { Text("Playlist name (optional)") },
                        supportingText = { Text("Puts the songs in a playlist, in this order. A playlist that already has this name gets them added.") },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(summary(list), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        FilterChip(selected = titleFirst, onClick = { titleFirst = !titleFirst }, label = { Text("Title comes first") })
                    }
                }
                items(list.unreadable) { u ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(u.text, maxLines = 2, color = MaterialTheme.colorScheme.error)
                        Text(
                            when (u.problem) {
                                SongList.Problem.NO_SEPARATOR -> "Left out. Put a dash between artist and title."
                                SongList.Problem.NOT_ONE_SONG -> "Left out. Paste playlist and album links in the box on the Downloads screen instead."
                            },
                            style = MaterialTheme.typography.bodySmall, color = Muted,
                        )
                    }
                }
                items(list.entries) { e ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        when (e) {
                            is SongList.Entry.Song -> { Text(e.title, maxLines = 1); Text("by ${e.artist}", maxLines = 1, style = MaterialTheme.typography.bodySmall, color = Muted) }
                            is SongList.Entry.Link -> { Text(e.source, maxLines = 1); Text("Link", style = MaterialTheme.typography.bodySmall, color = Muted) }
                        }
                    }
                }
            }
            Button(onClick = { onDownload(list.entries, playlist.trim().ifEmpty { null }) }, enabled = list.entries.isNotEmpty(), modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                Text(if (list.entries.isEmpty()) "Download" else "Download ${songs(list.entries.size)}")
            }
        }
    }
}

private fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"

private fun summary(l: SongList.Parsed): String = listOfNotNull(
    songs(l.entries.size).takeIf { l.entries.isNotEmpty() },
    "${l.unreadable.size} left out".takeIf { l.unreadable.isNotEmpty() },
    "${l.repeats} listed twice".takeIf { l.repeats > 0 },
).joinToString(" · ")
