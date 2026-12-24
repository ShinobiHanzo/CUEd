package dev.cued.app.ui.screens

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.cued.app.ui.SongNamesViewModel
import dev.cued.app.ui.components.EmptyHint
import dev.cued.app.ui.components.SectionHeader
import dev.cued.app.ui.theme.Muted
import dev.cued.app.ui.theme.Teal

/** Downloads saved under a channel's name, and songs saved twice. The user ticks; only ticked songs change. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongNamesScreen(vm: SongNamesViewModel, onBack: () -> Unit, onRemoved: (List<Long>) -> Unit) {
    val report by vm.report.collectAsState()
    val busy by vm.busy.collectAsState()
    val status by vm.status.collectAsState()
    val names by vm.tickedNames.collectAsState()
    val copies by vm.tickedCopies.collectAsState()
    val consent by vm.consent.collectAsState()
    val removed by vm.removed.collectAsState()
    var confirmRemove by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { vm.consentAnswered(it.resultCode == Activity.RESULT_OK) }
    LaunchedEffect(Unit) { vm.check() }
    LaunchedEffect(consent) { consent?.let { sender -> runCatching { launcher.launch(IntentSenderRequest.Builder(sender).build()) }.onFailure { vm.consentAnswered(false) } } }
    LaunchedEffect(removed) { if (removed.isNotEmpty()) { onRemoved(removed); vm.removed.value = emptyList() } }

    val r = report
    val extra = r?.copies.orEmpty().filter { it.keep.id in copies }.sumOf { it.extra.size }
    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text(if (extra == 1) "Delete 1 copy from this phone?" else "Delete $extra copies from this phone?") },
        text = { Text("The files are deleted for good. The song you keep takes over their playlists, plays and star.") },
        confirmButton = { TextButton(onClick = { confirmRemove = false; vm.removeTicked() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
    )

    Scaffold(topBar = {
        TopAppBar(title = { Text("Check song names") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Text("Finds downloads saved under a channel's name and songs saved twice. Only what you tick is changed.", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                busy?.let {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text(it, color = Muted) }
                }
                status?.let { Text(it, color = Teal, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            }
            if (r != null) {
                item {
                    SectionHeader("Wrong names", if (r.renames.isEmpty()) null else "The file is rewritten and checked; if that fails, the original is put back") {
                        if (r.renames.size > 1) TextButton(onClick = { vm.tickAllNames(names.size < r.renames.size) }) { Text(if (names.size < r.renames.size) "Tick all" else "Untick all") }
                    }
                    if (r.renames.isEmpty()) EmptyHint("None found")
                }
                items(r.renames, key = { "n${it.track.id}" }) { n ->
                    TickRow(n.track.id in names, { vm.tickName(n.track.id, it) }, n.title, "${n.track.artist}  →  ${n.artist}")
                }
                if (r.renames.isNotEmpty()) item {
                    Button(onClick = { vm.renameTicked() }, enabled = names.isNotEmpty() && busy == null, modifier = Modifier.padding(16.dp)) { Text("Rename ${names.size}") }
                }

                item {
                    SectionHeader("Saved more than once")
                    if (r.copies.isEmpty()) EmptyHint("None found")
                }
                items(r.copies, key = { "c${it.keep.id}" }) { c ->
                    val from = c.extra.joinToString { it.path?.substringAfterLast('/') ?: it.title }
                    TickRow(c.keep.id in copies, { vm.tickCopies(c.keep.id, it) }, "${c.keep.artist} - ${c.keep.title}", "Keep ${c.keep.path?.substringAfterLast('/') ?: "one"}; delete $from")
                }
                if (r.copies.isNotEmpty()) item {
                    OutlinedButton(onClick = { confirmRemove = true }, enabled = extra > 0 && busy == null, modifier = Modifier.padding(16.dp)) { Text(if (extra == 1) "Delete 1 copy…" else "Delete $extra copies…") }
                }

                if (r.lookUp.isNotEmpty()) item {
                    SectionHeader("Not sure yet", "${r.lookUp.size} song${if (r.lookUp.size == 1) "" else "s"} from YouTube with nothing on the phone to compare with. Looking them up needs a connection.")
                    OutlinedButton(onClick = { vm.lookUp() }, enabled = busy == null, modifier = Modifier.padding(16.dp)) { Text("Look up ${r.lookUp.size} online") }
                }
            }
            item { Spacer(Modifier.height(96.dp)) }
        }
    }
}

@Composable
private fun TickRow(ticked: Boolean, onTick: (Boolean) -> Unit, title: String, detail: String) {
    Row(Modifier.fillMaxWidth().clickable { onTick(!ticked) }.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = ticked, onCheckedChange = onTick)
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 3)
        }
    }
}
