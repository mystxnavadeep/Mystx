package com.mystx.app.ui.studio

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.R
import com.mystx.app.manager.CommandStudioStore
import com.mystx.app.manager.MystxFlowStore
import com.mystx.app.model.CommandCategory
import com.mystx.app.model.RichCommand
import com.mystx.app.ui.components.*

@Composable
fun CommandStudioScreen(
    store: CommandStudioStore,
    globalTemperature: Float,
    onEditCommand: (RichCommand) -> Unit,
    onCreateCommand: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val flowStore = remember(context) { MystxFlowStore(context) }
    var commands by remember { mutableStateOf(store.getRichCommands()) }
    var flows by remember { mutableStateOf(flowStore.getFlows()) }
    var studioTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Commands, 1 = Flows
    var editingFlowId by rememberSaveable { mutableStateOf<String?>(null) }
    var creatingNewFlow by rememberSaveable { mutableStateOf(false) }

    fun refresh() {
        commands = store.getRichCommands()
        flows = flowStore.getFlows()
    }

    if (creatingNewFlow || editingFlowId != null) {
        androidx.activity.compose.BackHandler {
            creatingNewFlow = false
            editingFlowId = null
        }
        val targetFlow = editingFlowId?.let { flowStore.getFlowById(it) }
        FlowEditorScreen(
            flowStore = flowStore,
            existingFlow = targetFlow,
            availableCommands = commands,
            onSaved = {
                creatingNewFlow = false
                editingFlowId = null
                refresh()
            },
            onBack = {
                creatingNewFlow = false
                editingFlowId = null
            },
        )
        return
    }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf(CommandCategory.ALL) }

    val filteredCommands =
        remember(commands, searchQuery, selectedCategory) {
            val categoryFilter =
                if (selectedCategory == CommandCategory.ALL) null else selectedCategory
            store.filter(commands, searchQuery, categoryFilter)
        }

    Column(
        modifier =
            Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 12.dp)
    ) {
        // Clean aligned header with inline "+ New" button (no eyebrow, no bloated banner)
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                if (onBack != null) {
                    MystIconButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        onClick = onBack,
                        modifier = Modifier.padding(end = 10.dp),
                    )
                }
                Text(
                    text = "Studio",
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            MystGradientButton(
                text = if (studioTab == 0) "New" else "New Flow",
                onClick = { if (studioTab == 0) onCreateCommand() else creatingNewFlow = true },
                leadingIcon = Icons.Default.Add,
            )
        }

        Segments(listOf("Commands", "Flows"), studioTab) { studioTab = it }
        Spacer(Modifier.height(12.dp))
        if (studioTab == 1) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                if (flows.isEmpty()) {
                    item {
                        MystCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text =
                                    "No Mystx Flows yet. Chain up to 8 AI commands into a single inline trigger (like /fmail).",
                                fontSize = 13.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(flows, key = { it.id }) { flow ->
                        MystCard(
                            modifier = Modifier.fillMaxWidth().clickable { editingFlowId = flow.id }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = flow.trigger,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier =
                                                Modifier.clip(RoundedCornerShape(8.dp))
                                                    .background(
                                                        MaterialTheme.colorScheme.primaryContainer
                                                    )
                                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "${flow.steps.size} steps",
                                            fontSize = 11.5.sp,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = flow.name,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (flow.description.isNotBlank()) {
                                        Text(
                                            text = flow.description,
                                            fontSize = 12.5.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Switch(
                                    colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = androidx.compose.ui.graphics.Color(0xFF30D158), checkedThumbColor = androidx.compose.ui.graphics.Color.White),
                                    checked = flow.enabled,
                                    onCheckedChange = { checked ->
                                        flowStore.setFlowEnabled(flow.id, checked)
                                        refresh()
                                    },
                                )
                            }
                        }
                    }
                }
            }
            return
        }

        SearchBox(searchQuery, stringResource(R.string.command_studio_search_hint)) {
            searchQuery = it
        }
        // Tailored Category Filter Chips (8dp radius, solid active accent)
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CommandCategory.FILTER_CATEGORIES.forEach { category ->
                val isSelected = selectedCategory == category
                val chipShape = RoundedCornerShape(24.dp)
                Box(
                    modifier =
                        Modifier.clip(chipShape)
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surface
                            )
                            .border(
                                width = 1.dp,
                                color =
                                    if (isSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outline,
                                shape = chipShape,
                            )
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectedCategory = category
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = category.displayName,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color =
                            if (isSelected) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Command Cards List
        if (filteredCommands.isEmpty()) {
            MystCard(modifier = Modifier.weight(1f)) {
                MystEmptyState(
                    icon = Icons.Default.Search,
                    message = stringResource(R.string.command_studio_empty_search),
                )
            }
        } else {

            Group(Modifier.weight(1f, fill = false)) {
                LazyColumn {
                    items(filteredCommands, key = { "${it.id}:${it.trigger}" }) { cmd ->
                        CommandStudioCard(
                            command = cmd,
                            globalTemperature = globalTemperature,
                            onToggleEnabled = { isEnabled ->
                                store.setEnabled(cmd.id, isEnabled)
                                refresh()
                            },
                            onClick = { onEditCommand(cmd) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandStudioCard(
    command: RichCommand,
    globalTemperature: Float,
    onToggleEnabled: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val tint = listOf(Blue, Mint, Violet, Rose, Orange)[command.category.ordinal % 5]
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Tile(
            when {
                command.trigger.endsWith("fix") -> Icons.Default.Done
                command.trigger.endsWith("translate") -> Icons.Default.Translate
                command.trigger.endsWith("reply") -> Icons.Default.Reply
                else -> Icons.Default.AutoAwesome
            },
            tint,
        )
        Column(Modifier.weight(1f)) {
            Text(
                command.trigger,
                color = MaterialTheme.colorScheme.primary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(command.name, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = command.enabled,
            onCheckedChange = onToggleEnabled,
            modifier = Modifier.semantics { contentDescription = "Enable ${command.name}" },
            colors =
                SwitchDefaults.colors(
                    checkedTrackColor = Color(0xFF30D158),
                    checkedThumbColor = Color.White,
                ),
        )
    }
    HorizontalDivider(
        Modifier.padding(start = 60.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}
