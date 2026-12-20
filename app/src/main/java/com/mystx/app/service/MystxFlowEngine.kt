package com.mystx.app.service

import android.content.Context
import com.mystx.app.api.AiPrompts
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.manager.CommandStudioStore
import com.mystx.app.manager.KeyManager
import com.mystx.app.model.MystxFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

sealed interface FlowOutcome {
    data class Success(val finalText: String, val stepsCompleted: Int) : FlowOutcome
    data object Cancelled : FlowOutcome
    data class Failed(
        val stepIndex: Int,
        val stepLabel: String,
        val message: String,
        val partialOutput: String? = null
    ) : FlowOutcome
}

/**
 * Sequential execution engine for Mystx Flow (up to 8 chained AI steps).
 * Pipes Step N's output into Step N+1's input with live progress callbacks,
 * coroutine cancellation support, AccessGate enforcement, and safe error handling.
 */
object MystxFlowEngine {

    suspend fun executeFlow(
        context: Context,
        flow: MystxFlow,
        initialInput: String,
        studioStore: CommandStudioStore,
        keyManager: KeyManager,
        geminiClient: GeminiClient,
        openAIClient: OpenAICompatibleClient,
        onStepProgress: (stepIndex: Int, totalSteps: Int, stepLabel: String) -> Unit = { _, _, _ -> }
    ): FlowOutcome {
        if (!AccessGateManager.hasAiAccess(context)) {
            AccessGateManager.launchUnlockPrompt(context)
            return FlowOutcome.Failed(
                stepIndex = 0,
                stepLabel = flow.name,
                message = "Watch a short video to unlock 6 hours of AI (or Go Pro)."
            )
        }

        val steps = flow.steps.take(MystxFlow.MAX_STEPS)
        if (steps.isEmpty()) {
            return FlowOutcome.Failed(0, flow.name, "Flow has no steps configured.")
        }

        val commandsByTrigger = studioStore.getRichCommands().associateBy { it.trigger.lowercase() }
        var currentText = initialInput
        var lastGoodOutput: String? = null

        for ((idx, step) in steps.withIndex()) {
            currentCoroutineContext().ensureActive()
            val label = step.label.ifBlank { step.commandTrigger ?: "Step ${idx + 1}" }
            onStepProgress(idx + 1, steps.size, label)

            val linkedCmd = step.commandTrigger?.lowercase()?.let { commandsByTrigger[it] }
            val template = when {
                step.customPrompt.isNotBlank() -> step.customPrompt
                linkedCmd != null -> linkedCmd.promptTemplate
                else -> "Process and refine the following text clearly."
            }
            val prompt = AiPrompts.command(template, linkedCmd?.trigger.orEmpty())
            val modelOverride = step.modelOverride ?: linkedCmd?.modelOverride
            val tempOverride = linkedCmd?.temperature

            val outcome = try {
                runTextCommand(
                    context = context,
                    keyManager = keyManager,
                    geminiClient = geminiClient,
                    openAIClient = openAIClient,
                    prompt = prompt,
                    text = currentText,
                    modelOverride = modelOverride,
                    temperatureOverride = tempOverride
                )
            } catch (e: CancellationException) {
                return FlowOutcome.Cancelled
            }

            when (outcome) {
                is CommandOutcome.Success -> {
                    currentText = outcome.text
                    lastGoodOutput = outcome.text
                }
                is CommandOutcome.Refusal -> {
                    return FlowOutcome.Failed(
                        stepIndex = idx + 1,
                        stepLabel = label,
                        message = "Model declined at step ${idx + 1} ($label).",
                        partialOutput = lastGoodOutput
                    )
                }
                is CommandOutcome.Unavailable -> {
                    return FlowOutcome.Failed(
                        stepIndex = idx + 1,
                        stepLabel = label,
                        message = outcome.message,
                        partialOutput = lastGoodOutput
                    )
                }
                is CommandOutcome.Failure -> {
                    return FlowOutcome.Failed(
                        stepIndex = idx + 1,
                        stepLabel = label,
                        message = outcome.message,
                        partialOutput = lastGoodOutput
                    )
                }
            }
        }

        return FlowOutcome.Success(finalText = currentText, stepsCompleted = steps.size)
    }
}
