package com.nx.android.feature.filepicker

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nx.android.R
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.data.AppLog
import com.nx.android.data.PickedFiles
import com.nx.android.domain.GAME_FILE_EXTENSIONS
import com.nx.android.domain.PickedPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Android's own file picker for a file request: every place it lists can be used (internal storage, SD card, USB
 * drive, cloud drives). A file the app can read by its path is used where it is; any other is copied into the
 * app's folder first, with its progress on screen.
 *
 * A game takes several files at once: the porter wants update 1.3.0 beside the base game, and files that have to
 * be copied have no folder to look in.
 *
 * A folder request opens the system's folder picker; only a folder with a path of its own can be used.
 *
 * [onUnavailable]: a phone without a document picker; the caller shows the built-in browser.
 */
@Composable
fun SystemFilePicker(req: PickerRequest, message: (Int, Array<out Any?>) -> String, onToast: (String) -> Unit,
                     onPicked: (File) -> Unit, onCancel: () -> Unit, onUnavailable: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    val game = req.extensions == GAME_FILE_EXTENSIONS

    fun s(id: Int, vararg args: Any?) = message(id, args)

    fun take(uris: List<Uri>) {
        if (uris.isEmpty()) { onCancel(); return }
        job = scope.launch {
            try {
                val files = PickedFiles(ctx.applicationContext)
                val items = withContext(Dispatchers.IO) { uris.map(files::inspect) }
                val wrong = items.firstOrNull { !matchesExtension(it.name, req.extensions) }
                if (wrong != null) {
                    onToast(s(R.string.picker_wrong_type, wrong.name, req.extensions.joinToString(", ") { ".$it" }))
                    onCancel()
                    return@launch
                }
                val inPlace = items.mapNotNull { it.file }
                // files read in place are enough when they share one folder, where the porter looks for the update
                val picked = if (inPlace.size == items.size && inPlace.map { it.parent }.distinct().size == 1) inPlace
                else withContext(Dispatchers.IO) {
                    val copies = files.copy(if (game) PickedFiles.GAMES else PickedFiles.slotOf(items.first().name), items, { !isActive }) { done, total -> progress = done to total }
                    if (game) PickedFiles.games(ctx) else copies
                }.also { found ->
                    // the update alone was chosen: its base game may be beside it
                    if (game && PickedPaths.baseOf(found.map { it.name to it.length() }) < 0) {
                        val beside = withContext(Dispatchers.IO) { baseBeside(found.first()) }
                        if (beside != null) { onPicked(beside); return@launch }
                    }
                }
                val base = if (game) PickedPaths.baseOf(picked.map { it.name to it.length() }) else 0
                if (base < 0) {
                    onToast(s(R.string.picker_no_base_game))
                    onCancel()
                } else onPicked(picked[base])
            } catch (e: CancellationException) {
                throw e
            } catch (e: PickedFiles.NoSpace) {
                onToast(s(R.string.picker_no_space, gb(e.needBytes), gb(e.freeBytes)))
                onCancel()
            } catch (e: Exception) {
                AppLog.line("[picker] a picked file could not be taken: $e")
                onToast(s(R.string.picker_failed, e.message ?: e.javaClass.simpleName))
                onCancel()
            }
        }
    }

    val one = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { take(listOfNotNull(it)) }
    val several = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { take(it) }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) onCancel()
        else job = scope.launch {
            val dir = withContext(Dispatchers.IO) { PickedFiles(ctx.applicationContext).folder(uri) }
            if (dir != null) onPicked(dir) else { onToast(s(R.string.picker_folder_unreachable)); onCancel() }
        }
    }
    // no MIME filter: .nsp and .keys have no type of their own, and a filter would grey them out
    LaunchedEffect(req) {
        try {
            if (req.mode == PickerMode.DIR) tree.launch(null)
            else if (game) { onToast(s(R.string.picker_game_hint)); several.launch(arrayOf("*/*")) } else one.launch(arrayOf("*/*"))
        } catch (e: ActivityNotFoundException) {
            onUnavailable()
        }
    }

    fun stop() { job?.cancel(); onCancel() }
    BackHandler { stop() }
    if (job != null) Column(
        Modifier.fillMaxSize().background(NxPalette.Background).padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    ) {
        val p = progress
        Text(stringResource(if (p == null) R.string.picker_reading else R.string.picker_copying),
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        if (p != null) {
            Text(stringResource(R.string.picker_copying_why), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (p.second > 0) {
                LinearProgressIndicator(progress = { (p.first.toFloat() / p.second).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text("${gb(p.first)} / ${gb(p.second)} GB", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        QuietButton(stringResource(R.string.common_cancel), onClick = ::stop)
    }
}

/** The base game in the folder of an update, by the title ID in its name */
private fun baseBeside(update: File): File? {
    val want = PickedPaths.titleId(update.name)?.dropLast(3)?.plus("000") ?: return null
    return update.parentFile?.listFiles().orEmpty().firstOrNull {
        it.isFile && PickedPaths.titleId(it.name) == want && matchesExtension(it.name, GAME_FILE_EXTENSIONS)
    }
}

private fun gb(bytes: Long): String = "%.1f".format(bytes / (1024.0 * 1024 * 1024))
