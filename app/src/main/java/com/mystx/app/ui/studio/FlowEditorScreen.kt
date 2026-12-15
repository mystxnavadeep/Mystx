package com.mystx.app.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.manager.MystxFlowStore
import com.mystx.app.model.MystxFlow
import com.mystx.app.model.MystxFlowStep
import com.mystx.app.model.RichCommand
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystIconButton
import com.mystx.app.ui.components.MystTextField
import java.util.UUID

/**
 * Mystx Flow Editor — Create, edit, reorder (up to 8 steps), assign custom inline triggers,
 * or delete chained AI workflows inside Command Studio.
 */
@Composable
fun FlowEditorScreen(
    flowStore: MystxFlowStore,
    existingFlow: MystxFlow?,
    availableCommands: List<RichCommand>,
    onSaved: () -> Unit,
    onBack: () -> Unit
) {
    var name by remember { mutableStateOf(existingFlow?.name ?: "") }
    var trigger by remember { mutableStateOf(existingFlow?.trigger ?: "/") }
    var description by remember { mutableStateOf(existingFlow?.description ?: "") }
    var enabled by remember { mutableStateOf(existingFlow?.enabled ?: true) }
    var steps by remember {
        mutableStateOf(
            existingFlow?.steps?.ifEmpty {
                listOf(MystxFlowStep(label = { Text("Step 1") }, customPrompt = ""))
            } ?: listOf(MystxFlowStep(label = { Text("Step 1") }, customPrompt = ""))
        )
    }
    var errorText by remember { mutableStateOf<String?>(null) }
    var pickingCommandForIndex by remember { mutableStateOf<Int?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MystIconButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    onClick = onBack,
                    modifier = Modifier.padding(end = 10.dp)
                )
                Column {
                    Text(
                        text = if (existingFlow == null) "New Mystx Flow" else "Edit Flow",
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "${steps.size} / ${MystxFlow.MAX_STEPS} chained steps",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (existingFlow != null) {
                IconButton(onClick = {
                    flowStore.deleteFlow(existingFlow.id)
                    onSaved()
                }) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete Flow",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        MystCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MystTextField(
                    value = name,
                    onValueChange = { name = it; errorText = null },
                    label = { Text("Flow Name (e.g. Polish & Tenglish)") },
                    modifier = Modifier.fillMaxWidth()
                )
                MystTextField(
                    value = trigger,
                    onValueChange = { trigger = it.replace(" ", ""); errorText = null },
                    label = { Text("Inline Trigger (e.g. /fteng)") },
                    modifier = Modifier.fillMaxWidth()
                )
                MystTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Short Description (optional)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Enabled for inline & Omni execution",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Sequential Steps",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            if (steps.size < MystxFlow.MAX_STEPS) {
                FilledTonalButton(
                    onClick = {
                        steps = steps + MystxFlowStep(
                            id = UUID.randomUUID().toString(),
                            label = { Text("Step ${steps.size + 1}") },
                            customPrompt = ""
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add Step", fontSize = 12.5.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        steps.forEachIndexed { idx, step ->
            MystCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer)
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "STEP ${idx + 1}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            if (!step.commandTrigger.isNullOrBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Linked ${step.commandTrigger}",
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                enabled = idx > 0,
                                onClick = {
                                    val mutable = steps.toMutableList()
                                    val item = mutable.removeAt(idx)
                                    mutable.add(idx - 1, item)
                                    steps = mutable
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.ArrowUpward, contentDescription = "Move Up", modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                enabled = idx < steps.lastIndex,
                                onClick = {
                                    val mutable = steps.toMutableList()
                                    val item = mutable.removeAt(idx)
                                    mutable.add(idx + 1, item)
                                    steps = mutable
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.ArrowDownward, contentDescription = "Move Down", modifier = Modifier.size(18.dp))
                            }
                            if (steps.size > 1) {
                                IconButton(
                                    onClick = {
                                        steps = steps.filterIndexed { i, _ -> i != idx }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Remove Step",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    MystTextField(
                        value = step.label,
                        onValueChange = { newLabel ->
                            steps = steps.mapIndexed { i, s -> if (i == idx) s.copy(label = newLabel) else s }
                        },
                        label = { Text("Step Label") },
                        modifier = Modifier.fillMaxWidth()
                    )

                    MystTextField(
                        value = step.customPrompt,
                        onValueChange = { newPrompt ->
                            steps = steps.mapIndexed { i, s -> if (i == idx) s.copy(customPrompt = newPrompt) else s }
                        },
                        label = { Text("Instruction / Prompt for Step ${idx + 1}") },
                        modifier = Modifier.fillMaxWidth()
                    )

                    TextButton(
                        onClick = { pickingCommandForIndex = idx },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("Load prompt from existing Mystx command →", fontSize = 12.sp)
                    }
                }
            }
        }

        errorText?.let { err ->
            Text(
                text = err,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.5.sp,
                modifier = Modifier.padding(vertical = 6.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        MystGradientButton(
            text = if (existingFlow == null) "Save Mystx Flow" else "Update Flow",
            onClick = {
                val cleanName = name.trim()
                val cleanTrigger = trigger.trim()
                val validSteps = steps.filter { it.customPrompt.isNotBlank() || !it.commandTrigger.isNullOrBlank() }
                when {
                    cleanName.isEmpty() -> errorText = "Enter a flow name."
                    cleanTrigger.length < 2 -> errorText = "Enter an inline trigger (e.g. /fmail)."
                    validSteps.isEmpty() -> errorText = "Add at least one step with an instruction."
                    else -> {
                        val toSave = MystxFlow(
                            id = existingFlow?.id ?: UUID.randomUUID().toString(),
                            name = cleanName,
                            trigger = cleanTrigger,
                            description = description.trim(),
                            steps = validSteps.take(MystxFlow.MAX_STEPS),
                            enabled = enabled
                        )
                        flowStore.saveFlow(toSave)
                        onSaved()
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(24.dp))
    }

    val pickIdx = pickingCommandForIndex
    if (pickIdx != null) {
        AlertDialog(
            onDismissRequest = { pickingCommandForIndex = null },
            title = { Text("Pick a Mystx Command") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    availableCommands.forEach { cmd ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .clickable {
                                    steps = steps.mapIndexed { i, s ->
                                        if (i == pickIdx) {
                                            s.copy(
                                                label = cmd.name.ifBlank { cmd.trigger },
                                                commandTrigger = cmd.trigger,
                                                customPrompt = cmd.prompt
                                            )
                                        } else s
                                    }
                                    pickingCommandForIndex = null
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(cmd.name.ifBlank { cmd.trigger }, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                                Text(cmd.trigger, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickingCommandForIndex = null }) { Text("Close") }
            }
        )
    }
}
