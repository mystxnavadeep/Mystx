package com.mystx.app.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.api.CommunityChatMessage
import com.mystx.app.api.CommunityCommandPack
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.manager.CommandManager
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystPill
import com.mystx.app.ui.components.MystTonalButton
import kotlinx.coroutines.launch
import org.json.JSONArray

@Composable
fun CommunityHubScreen(
    commandManager: CommandManager,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }
    var packs by remember { mutableStateOf<List<CommunityCommandPack>>(emptyList()) }
    var messages by remember { mutableStateOf<List<CommunityChatMessage>>(emptyList()) }
    var chatInput by remember { mutableStateOf("") }
    var referralInput by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf(MystxCloudClient.getSession(context)) }

    LaunchedEffect(selectedTab) {
        if (selectedTab == 0) packs = MystxCloudClient.fetchCommunityCommands()
        if (selectedTab == 1) messages = MystxCloudClient.fetchCommunityChat()
        if (selectedTab == 2) session = MystxCloudClient.syncProfile(context) ?: session
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                text = "Mystx Community & Referrals",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        TabRow(selectedTabIndex = selectedTab, containerColor = MaterialTheme.colorScheme.background) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Commands") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Chat") })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Referrals") })
        }

        Spacer(modifier = Modifier.height(12.dp))

        when (selectedTab) {
            0 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Shared Command Packs",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    MystTonalButton(
                        text = "Share My Pack",
                        onClick = {
                            scope.launch {
                                val exported = commandManager.exportCommands()
                                val res = MystxCloudClient.publishCommunityCommand(
                                    context,
                                    title = "My Mystx Command Pack",
                                    category = "Productivity",
                                    commandJson = exported
                                )
                                Toast.makeText(
                                    context,
                                    res.fold({ "Pack shared to Community!" }, { it.message ?: "Sign in first" }),
                                    Toast.LENGTH_SHORT
                                ).show()
                                packs = MystxCloudClient.fetchCommunityCommands()
                            }
                        }
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                    items(packs, key = { it.id }) { pack ->
                        MystCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(pack.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    Text(
                                        text = "by ${pack.authorName} · ${pack.category}",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                MystTonalButton(
                                    text = "Import",
                                    onClick = {
                                        val ok = commandManager.importCommands(pack.commandJson)
                                        val count = if (ok) {
                                            runCatching { JSONArray(pack.commandJson).length() }.getOrDefault(0)
                                        } else 0
                                        Toast.makeText(
                                            context,
                                            if (ok) "Imported $count commands!" else "Could not import command pack",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            1 -> {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    items(messages, key = { it.id }) { msg ->
                        MystCard {
                            Text(msg.userName, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(msg.message, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = chatInput,
                        onValueChange = { chatInput = it },
                        placeholder = { Text("Ask or share tips...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    MystGradientButton(
                        text = "Send",
                        onClick = {
                            if (chatInput.isNotBlank()) {
                                val textToSend = chatInput
                                chatInput = ""
                                scope.launch {
                                    val res = MystxCloudClient.sendCommunityMessage(context, textToSend)
                                    if (res.isFailure) {
                                        Toast.makeText(context, res.exceptionOrNull()?.message ?: "Sign in to chat", Toast.LENGTH_SHORT).show()
                                    } else {
                                        messages = MystxCloudClient.fetchCommunityChat()
                                    }
                                }
                            }
                        }
                    )
                }
            }

            2 -> {
                val myCode = session?.referralCode?.ifBlank { "Sign in to get code" } ?: "Sign in to get code"
                MystCard {
                    Text("Invite Friends, Earn Free Pro", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Share your code. Every 3 friends who join unlock +7 days of Mystx Built-in AI Pro automatically!",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MystPill(text = myCode)
                        MystGradientButton(
                            text = "Share Code",
                            onClick = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(
                                        Intent.EXTRA_TEXT,
                                        "Try Mystx Android AI OS (mystx.in) with my invite code: $myCode"
                                    )
                                }
                                try {
                                    context.startActivity(Intent.createChooser(share, "Share Mystx Invite"))
                                } catch (_: Exception) {
                                }
                            }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                MystCard {
                    Text("Have a Friend's Code?", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = referralInput,
                        onValueChange = { referralInput = it.uppercase().take(6) },
                        placeholder = { Text("Enter 6-letter code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    MystTonalButton(
                        text = "Apply Referral Code",
                        onClick = {
                            scope.launch {
                                val res = MystxCloudClient.claimReferralCode(context, referralInput)
                                statusMsg = res.fold({ it }, { it.message ?: "Failed" })
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!statusMsg.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(statusMsg.orEmpty(), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}
