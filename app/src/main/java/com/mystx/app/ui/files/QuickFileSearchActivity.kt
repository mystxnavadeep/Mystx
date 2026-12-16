package com.mystx.app.ui.files

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mystx.app.service.QuickFileSearch
import com.mystx.app.ui.theme.MystxTheme

class QuickFileSearchActivity : ComponentActivity() {
    private var folders by mutableStateOf<List<Uri>>(emptyList())
    private var message by mutableStateOf("")
    private var request by mutableIntStateOf(0)

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                folders = QuickFileSearch.grantedFolders(this)
                message = "Folder access added."
                request++
            } catch (_: Exception) {
                message = "Could not keep access to this folder. Try another folder."
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        folders = QuickFileSearch.grantedFolders(this)
        val initialQuery = intent.getStringExtra(EXTRA_QUERY).orEmpty().take(200)
        setContent {
            MystxTheme(forceLight = true) {
                Surface(Modifier.fillMaxSize()) {
                    var query by rememberSaveable { mutableStateOf(initialQuery) }
                    var submitted by rememberSaveable { mutableStateOf(initialQuery) }
                    var result by remember { mutableStateOf<QuickFileSearch.Result?>(null) }
                    var loading by remember { mutableStateOf(false) }
                    LaunchedEffect(request, folders, submitted) {
                        result = null
                        if (submitted.isBlank() || folders.isEmpty()) {
                            loading = false
                        } else {
                            loading = true
                            try {
                                result = QuickFileSearch.search(applicationContext, folders, submitted)
                            } finally { loading = false }
                        }
                    }
                    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Quick File Search", style = MaterialTheme.typography.headlineSmall)
                        Text("Search filenames in folders you choose. No all-files permission or upload to Mystx servers.")
                        OutlinedTextField(query, { query = it.take(200) }, label = { Text("Search filenames") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { submitted = query.trim(); request++ },
                                enabled = query.isNotBlank() && folders.isNotEmpty() && !loading) { Text("Search") }
                            OutlinedButton(onClick = { folderPicker.launch(null) }, enabled = !loading) { Text("Add folder") }
                        }
                        if (message.isNotBlank()) Text(message)
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(folders, key = { it.toString() }) { folder ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(folder.lastPathSegment.orEmpty().substringAfterLast(':').ifBlank { "Selected folder" },
                                        modifier = Modifier.weight(1f))
                                    TextButton(onClick = {
                                        try {
                                            contentResolver.releasePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            folders = QuickFileSearch.grantedFolders(this@QuickFileSearchActivity)
                                            request++
                                        } catch (_: Exception) { message = "Folder access could not be removed." }
                                    }, enabled = !loading) { Text("Remove") }
                                }
                            }
                            if (folders.isEmpty()) item { Text("Add Documents, Downloads, or another folder allowed by Android.") }
                            if (loading) item { CircularProgressIndicator(); Text("Searching filenames…") }
                            result?.let { found ->
                                item {
                                    Text("Results for: " + submitted + " · " + found.hits.size)
                                    if (found.limited) Text("Search limit reached. Narrow the query or choose a smaller folder.")
                                    if (found.inaccessible > 0) Text("Some folders could not be read.")
                                    if (found.hits.isEmpty()) Text("No matching files found.")
                                }
                                items(found.hits, key = { it.uri.toString() }) { hit ->
                                    OutlinedCard(Modifier.fillMaxWidth()) {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(hit.name, style = MaterialTheme.typography.titleMedium)
                                            Text(hit.folder, style = MaterialTheme.typography.bodySmall)
                                            Row {
                                                TextButton(onClick = { openFile(hit) }) { Text("Open") }
                                                TextButton(onClick = { shareFile(hit) }) { Text("Share") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        TextButton(onClick = { finish() }) { Text("Close") }
                    }
                }
            }
        }
    }

    private fun openFile(hit: QuickFileSearch.Hit) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(hit.uri, hit.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = ClipData.newRawUri(hit.name, hit.uri) })
        } catch (_: Exception) { message = "No compatible app can open this file, or access expired." }
    }

    private fun shareFile(hit: QuickFileSearch.Hit) {
        try {
            val send = Intent(Intent.ACTION_SEND).setType(hit.mime)
                .putExtra(Intent.EXTRA_STREAM, hit.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = ClipData.newRawUri(hit.name, hit.uri) }
            startActivity(Intent.createChooser(send, "Share file"))
        } catch (_: Exception) { message = "Could not share this file." }
    }

    companion object {
        private const val EXTRA_QUERY = "com.mystx.app.files.QUERY"
        fun createIntent(context: Context, query: String): Intent =
            Intent(context, QuickFileSearchActivity::class.java).putExtra(EXTRA_QUERY, query.take(200))
    }
}
