package com.mystx.app.ui

import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mystx.app.model.HistoryManager
import com.mystx.app.ui.components.*
import com.mystx.app.ui.components.ScreenTitle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@android.annotation.SuppressLint("NonObservableLocale")
@Composable
fun HistoryScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var history by remember { mutableStateOf(emptyList<HistoryManager.HistoryItem>()) }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            history = withContext(Dispatchers.IO) { HistoryManager.getHistory(context) }
        }
    }

    var query by remember { mutableStateOf("") }
    var viewing by remember { mutableStateOf<HistoryManager.HistoryItem?>(null) }
    val rows =
        history.filter {
            listOf(it.commandTrigger, it.originalText, it.response).any { value ->
                value.contains(query.trim(), true)
            }
        }
    val date = remember { SimpleDateFormat("MMM d, yyyy", Locale.getDefault()) }
    val clock = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val today = date.format(Date())
    val yesterday =
        date.format(
            java.util.Calendar.getInstance().apply { add(java.util.Calendar.DATE, -1) }.time
        )
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
        ScreenTitle("History")
        SearchBox(query, "Search history") { query = it }
        if (rows.isEmpty()) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Tile(Icons.Default.History, Blue, 52.dp)
                Spacer(Modifier.height(16.dp))
                Text(
                    if (query.isBlank()) "No history yet" else "No matching entries",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    if (query.isBlank()) "Select text to explain or try a command."
                    else "Try another search.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Column(Modifier.verticalScroll(tabScroll())) {
                rows
                    .groupBy { date.format(Date(it.timestamp)) }
                    .forEach { (day, entries) ->
                        SectionLabel(
                            when (day) {
                                today -> "Today"
                                yesterday -> "Yesterday"
                                else -> day
                            }
                        )
                        Group {
                            entries.forEachIndexed { index, item ->
                                val label =
                                    item.commandTrigger
                                        .trimStart { !it.isLetterOrDigit() }
                                        .ifBlank { "Command" }
                                val icon =
                                    when (label.lowercase()) {
                                        "translate" -> Icons.Default.Translate
                                        "reply" -> Icons.AutoMirrored.Filled.Reply
                                        "fix" -> Icons.Default.Done
                                        else -> Icons.Default.AutoAwesome
                                    }
                                Option(
                                    icon,
                                    listOf(Blue, Violet, Rose, Mint)[label.length % 4],
                                    label.replaceFirstChar { it.uppercase() },
                                    if (item.isSelection) "Selected text" else "Writing command",
                                    last = index == entries.lastIndex,
                                    value = clock.format(Date(item.timestamp)),
                                ) {
                                    viewing = item
                                }
                            }
                        }
                    }
            }
        }
    }
    viewing?.let { item ->
        DetailSheet(item.commandTrigger, { viewing = null }) {
            SectionLabel("Original")
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(item.originalText)
            }
            SectionLabel("Result")
            androidx.compose.foundation.text.selection.SelectionContainer { Text(item.response) }
        }
    }
}
