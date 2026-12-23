package com.mystx.app.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.api.CommunityChatMessage
import com.mystx.app.api.CommunityCommandPack
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.manager.CommandManager
import com.mystx.app.manager.CommandPacks
import com.mystx.app.manager.CommandStudioStore
import com.mystx.app.ui.components.*
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystPill
import com.mystx.app.ui.components.MystTonalButton
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun CommunityHubScreen(commandManager: CommandManager, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val commandStore =
        remember(context, commandManager) { CommandStudioStore(context, commandManager) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var packSearch by remember { mutableStateOf("") }
    var reviewing by remember { mutableStateOf<CommunityCommandPack?>(null) }
    val prefix = commandManager.getTriggerPrefix()
    var packs by remember { mutableStateOf<List<CommunityCommandPack>>(emptyList()) }
    var messages by remember { mutableStateOf<List<CommunityChatMessage>>(emptyList()) }
    var chatInput by remember { mutableStateOf("") }
    var referralInput by remember { mutableStateOf("") }
    var referralAlreadyClaimed by remember {
        mutableStateOf(MystxCloudClient.hasClaimedReferral(context))
    }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf(MystxCloudClient.getSession(context)) }

    LaunchedEffect(selectedTab) {
        if (selectedTab == 0) packs = MystxCloudClient.fetchCommunityCommands()
        if (selectedTab == 1) messages = MystxCloudClient.fetchCommunityChat()
        if (selectedTab == 2) session = MystxCloudClient.syncProfile(context) ?: session
    }

    reviewing?.let { pack ->
        val commands =
            remember(pack.commandJson, prefix) { CommandPacks.parse(pack.commandJson, prefix) }

        DetailSheet(pack.title, { reviewing = null }) {
            Column {
                Text("Review these prompts before use. Existing shortcuts will be skipped.")
                if (commands.isEmpty()) Text("No valid commands in this pack.")
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(commands) { command ->
                        Text(
                            command.trigger,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        if (command.prompt.contains("{screen_text}")) {
                            Text("Uses screen context", color = MaterialTheme.colorScheme.error)
                        }
                        Text(command.prompt, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            MystGradientButton(
                "Add new commands",
                onClick = {
                    val added = commandManager.addPack(commands)
                    Toast.makeText(
                            context,
                            "Added $added of ${commands.size} commands",
                            Toast.LENGTH_SHORT,
                        )
                        .show()
                    reviewing = null
                },
                enabled = commands.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                text = "Community",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        Segments(listOf("Commands", "Chat", "Referrals"), selectedTab) { selectedTab = it }

        Spacer(modifier = Modifier.height(12.dp))

        when (selectedTab) {
            0 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Shared Command Packs",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    var showShareDialog by remember { mutableStateOf(false) }
                    var shareTitle by remember { mutableStateOf("") }
                    var shareCategory by remember { mutableStateOf("Productivity") }
                    val allMyCommands =
                        remember(commandStore, showShareDialog) { commandStore.getRichCommands() }
                    val selectedTriggers =
                        remember(showShareDialog) { mutableStateListOf<String>() }

                    MystTonalButton(text = "Share Pack", onClick = { showShareDialog = true })

                    if (showShareDialog) {
                        AlertDialog(
                            onDismissRequest = { showShareDialog = false },
                            title = {
                                Text("Share Selected Commands", fontWeight = FontWeight.Bold)
                            },
                            text = {
                                Column(
                                    modifier = Modifier.heightIn(max = 380.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = shareTitle,
                                        onValueChange = { shareTitle = it },
                                        label = { Text("Pack Name (e.g. Telugu Chat Pack)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Text(
                                        text =
                                            "Published prompts and snippets are public with your name or email prefix. Check for private data. (${selectedTriggers.size} selected):",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    LazyColumn(
                                        modifier = Modifier.weight(1f, fill = false),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        items(allMyCommands, key = { it.trigger }) { cmd ->
                                            val checked = selectedTriggers.contains(cmd.trigger)
                                            Row(
                                                modifier =
                                                    Modifier.fillMaxWidth()
                                                        .clickable {
                                                            if (checked)
                                                                selectedTriggers.remove(cmd.trigger)
                                                            else selectedTriggers.add(cmd.trigger)
                                                        }
                                                        .padding(vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Checkbox(
                                                    checked = checked,
                                                    onCheckedChange = {
                                                        if (it) {
                                                            if (
                                                                !selectedTriggers.contains(
                                                                    cmd.trigger
                                                                )
                                                            )
                                                                selectedTriggers.add(cmd.trigger)
                                                        } else {
                                                            selectedTriggers.remove(cmd.trigger)
                                                        }
                                                    },
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        cmd.trigger,
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = 13.sp,
                                                    )
                                                    Text(
                                                        cmd.promptTemplate.take(55),
                                                        fontSize = 11.sp,
                                                        color =
                                                            MaterialTheme.colorScheme
                                                                .onSurfaceVariant,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        val chosen =
                                            allMyCommands.filter {
                                                selectedTriggers.contains(it.trigger)
                                            }
                                        if (chosen.isEmpty()) {
                                            Toast.makeText(
                                                    context,
                                                    "Select at least 1 command to share",
                                                    Toast.LENGTH_SHORT,
                                                )
                                                .show()
                                            return@TextButton
                                        }
                                        val arr = JSONArray()
                                        chosen.forEach { c ->
                                            arr.put(
                                                JSONObject().apply {
                                                    put("trigger", c.trigger)
                                                    put("prompt", c.promptTemplate)
                                                    put("promptTemplate", c.promptTemplate)
                                                    put("type", c.type.name)
                                                }
                                            )
                                        }
                                        val packName =
                                            shareTitle.trim().ifBlank {
                                                "${chosen.first().trigger} Pack (${chosen.size})"
                                            }
                                        showShareDialog = false
                                        scope.launch {
                                            val res =
                                                MystxCloudClient.publishCommunityCommand(
                                                    context,
                                                    title = packName,
                                                    category = shareCategory,
                                                    commandJson = arr.toString(),
                                                )
                                            Toast.makeText(
                                                    context,
                                                    res.fold(
                                                        { "Shared ${chosen.size} command(s)!" },
                                                        { it.message ?: "Sign in first" },
                                                    ),
                                                    Toast.LENGTH_SHORT,
                                                )
                                                .show()
                                            packs = MystxCloudClient.fetchCommunityCommands()
                                        }
                                    }
                                ) {
                                    Text("Share")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showShareDialog = false }) { Text("Cancel") }
                            },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = packSearch,
                    onValueChange = { packSearch = it },
                    label = { Text("Search packs, authors or shortcuts") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val matches =
                    remember(packs, packSearch) {
                        (CommandPacks.bundled + packs).filter { pack ->
                            listOf(pack.title, pack.authorName, pack.category, pack.commandJson)
                                .any { it.contains(packSearch.trim(), ignoreCase = true) }
                        }
                    }
                if (matches.isEmpty()) Text("No matching packs.")
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(matches, key = { it.id }) { pack ->
                        MystCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val previewItems =
                                    remember(pack.commandJson, prefix) {
                                        CommandPacks.parse(pack.commandJson, prefix)
                                    }
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        pack.title,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 15.sp,
                                    )
                                    Text(
                                        text =
                                            "by ${pack.authorName} · ${previewItems.size} cmd(s) · ${pack.category}",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (previewItems.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        previewItems.take(4).forEach { (trig, desc) ->
                                            Text(
                                                text = "$trig — $desc",
                                                fontSize = 11.5.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 2,
                                            )
                                        }
                                        if (previewItems.size > 4) {
                                            Text(
                                                text =
                                                    "+${previewItems.size - 4} more commands inside",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                MystTonalButton(text = "Review", onClick = { reviewing = pack })
                            }
                        }
                    }
                }
            }

            1 -> {
                Text(
                    "Chat is public with your profile name or email prefix. Keep personal details private.",
                    style = MaterialTheme.typography.bodySmall,
                )
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(messages, key = { it.id }) { msg ->
                        MystCard {
                            Text(
                                msg.userName,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                msg.message,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = chatInput,
                        onValueChange = { chatInput = it },
                        placeholder = { Text("Ask or share tips...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    MystGradientButton(
                        text = "Send",
                        onClick = {
                            if (chatInput.isNotBlank()) {
                                val textToSend = chatInput
                                chatInput = ""
                                scope.launch {
                                    val res =
                                        MystxCloudClient.sendCommunityMessage(context, textToSend)
                                    if (res.isFailure) {
                                        Toast.makeText(
                                                context,
                                                res.exceptionOrNull()?.message ?: "Sign in to chat",
                                                Toast.LENGTH_SHORT,
                                            )
                                            .show()
                                    } else {
                                        messages = MystxCloudClient.fetchCommunityChat()
                                    }
                                }
                            }
                        },
                    )
                }
            }

            2 -> {
                val myCode =
                    session?.referralCode?.ifBlank { "Sign in to get code" }
                        ?: "Sign in to get code"
                MystCard {
                    Text(
                        "Invite Friends, Earn Free Pro",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text =
                            "Share your code. Every 3 friends who join unlock +7 days of Mystx Built-in AI Pro automatically!",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MystPill(text = myCode)
                        MystGradientButton(
                            text = "Share Code",
                            onClick = {
                                val share =
                                    Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(
                                            Intent.EXTRA_TEXT,
                                            "Try Mystx Android AI OS (mystx.in) with my invite code: $myCode",
                                        )
                                    }
                                context.startActivity(
                                    Intent.createChooser(share, "Share Mystx Invite")
                                )
                            },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                MystCard {
                    Text(
                        "Have a Friend's Code?",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = referralInput,
                        onValueChange = { referralInput = it.uppercase().take(6) },
                        placeholder = { Text("Enter 6-letter code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    MystTonalButton(
                        text = "Apply Referral Code",
                        onClick = {
                            scope.launch {
                                val res = MystxCloudClient.claimReferralCode(context, referralInput)
                                if (
                                    res.isSuccess ||
                                        (res.exceptionOrNull()
                                            ?.message
                                            ?.contains("already", true) == true)
                                ) {
                                    MystxCloudClient.markReferralClaimed(context)
                                    referralAlreadyClaimed = true
                                }
                                statusMsg = res.fold({ it }, { it.message ?: "Failed" })
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!statusMsg.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            statusMsg.orEmpty(),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

/** Accept legacy community promptTemplate fields while keeping the normal backup format. */
private fun normalizeCommunityCommandJson(commandJson: String): String? {
    return try {
        val trimmed = commandJson.trim()
        val root = if (trimmed.startsWith("{")) JSONObject(trimmed) else null
        val commands =
            when {
                root != null -> root.optJSONArray("commands") ?: return null
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> return null
            }
        for (index in 0 until commands.length()) {
            val command = commands.optJSONObject(index) ?: continue
            if (command.isNull("prompt") || command.optString("prompt", "").isBlank()) {
                val legacyPrompt =
                    if (command.isNull("promptTemplate")) ""
                    else {
                        command.optString("promptTemplate", "")
                    }
                if (legacyPrompt.isNotBlank()) command.put("prompt", legacyPrompt)
            }
        }
        root?.toString() ?: commands.toString()
    } catch (_: Exception) {
        null
    }
}

private fun extractCommandPreviews(commandJson: String): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    try {
        val trimmed = commandJson.trim()
        val arr =
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    obj.optJSONArray("commands") ?: JSONArray()
                }
                else -> JSONArray()
            }
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val trig = item.optString("trigger", item.optString("name", "")).trim()
            val desc =
                item
                    .optString(
                        "promptTemplate",
                        item.optString("prompt", item.optString("description", "")),
                    )
                    .trim()
            if (trig.isNotBlank()) {
                val shortDesc = if (desc.length > 72) desc.take(69) + "..." else desc
                out.add(trig to shortDesc)
            }
        }
    } catch (_: Exception) {}
    return out
}
