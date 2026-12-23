package com.mystx.app.service

import androidx.core.graphics.toColorInt
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.mystx.app.model.MystxFlow
import com.mystx.app.model.RichCommand
import com.mystx.app.model.VaultItem

sealed interface OmniAction {
    data class RunAiCommand(val command: RichCommand) : OmniAction
    data class RunFlow(val flow: MystxFlow) : OmniAction
    data class InsertVaultItem(val item: VaultItem) : OmniAction
    data class RunPowerAction(val key: String, val label: String) : OmniAction
}

private enum class OmniFilter(val label: String) {
    ALL("All"),
    AI("AI  /"),
    FLOWS("Flows"),
    VAULT("Vault  @"),
    POWER("Power  ⚡")
}

/**
 * Mystx Omni — Lightweight System-Wide Floating Command Palette.
 *
 * - Runs as a TYPE_ACCESSIBILITY_OVERLAY without opening any full-screen Activity.
 * - Searches and executes AI Commands (`/`), Mystx Flows, Vault items (`@`), and
 *   Local Power Actions (Super Lens `~`, Date/Time, Flashlight, Calculator hint).
 * - Styled in the Mystx Obsidian-Cyan Liquid Glass visual identity.
 */
class MystxOmniOverlay(
    private val context: Context,
    private val mainHandler: Handler
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private var rootView: View? = null

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    private fun roundedBg(fillHex: String, radiusDp: Int, strokeHex: String? = null, strokeDp: Int = 1): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fillHex.toColorInt())
            if (strokeHex != null) setStroke(dp(strokeDp), strokeHex.toColorInt())
        }
    }

    fun isShowing(): Boolean = rootView != null

    fun dismiss() {
        mainHandler.post { dismissInternal() }
    }

    private fun dismissInternal() {
        val v = rootView ?: return
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Throwable) {
            try { wm?.removeView(v) } catch (_: Throwable) {}
        }
        rootView = null
    }

    fun show(
        commands: List<RichCommand>,
        flows: List<MystxFlow>,
        vaultItems: List<VaultItem>,
        onSelect: (OmniAction) -> Unit,
        onDismissed: () -> Unit = {}
    ) {
        mainHandler.post {
            dismissInternal()
            val manager = wm ?: return@post
            val powerActions = listOf(
                OmniAction.RunPowerAction("lens_ocr", "Super Lens OCR (~) · Extract / Translate / Solve"),
                OmniAction.RunPowerAction("lens_qr", "Super Lens QR Scanner (⊞)"),
                OmniAction.RunPowerAction("insert_date", "@date · Insert Today's Date"),
                OmniAction.RunPowerAction("insert_time", "@time · Insert Current Time"),
                OmniAction.RunPowerAction("toggle_flash", "!flash · Toggle Flashlight")
            )

            var activeFilter = OmniFilter.ALL
            var queryText = ""

            val backdrop = FrameLayout(context).apply {
                setBackgroundColor("#8C000000".toColorInt())
                setOnClickListener {
                    dismissInternal()
                    onDismissed()
                }
            }

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg("#F21C1C1E", 22, "#4D64D2FF", 1)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                elevation = dp(16).toFloat()
                isClickable = true
                isFocusable = true
            }

            // Header row
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleTv = TextView(context).apply {
                text = context.getString(com.mystx.app.R.string.overlay_omni_name)
                setTextColor("#AEAEB2".toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.14f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val symbolHint = TextView(context).apply {
                text = "/  @  !  =  ~"
                setTextColor("#64D2FF".toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(0, 0, dp(10), 0)
            }
            val closeBtn = TextView(context).apply {
                text = "✕"
                setTextColor("#E8FDFF".toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = roundedBg("#330A84FF", 14, "#5964D2FF", 1)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener {
                    dismissInternal()
                    onDismissed()
                }
            }
            header.addView(titleTv)
            header.addView(symbolHint)
            header.addView(closeBtn)
            card.addView(header)

            // Search input pill
            val searchInput = EditText(context).apply {
                hint = "Search commands, flows, vault, or power actions…"
                setHintTextColor("#80AEAEB2".toColorInt())
                setTextColor("#FFFFFF".toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                isSingleLine = true
                background = roundedBg("#CC2C2C2E", 14, "#4D64D2FF", 1)
                setPadding(dp(14), dp(11), dp(14), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            }
            card.addView(searchInput)

            // Filter pills row
            val filterScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            }
            val filterRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val filterButtons = HashMap<OmniFilter, TextView>()

            // Results container
            val resultsScroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(290)
                ).apply { topMargin = dp(10) }
            }
            val resultsCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            resultsScroll.addView(resultsCol)

            fun addRow(badge: String, title: String, subtitle: String, badgeBg: String, action: OmniAction) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBg("#992C2C2E", 14, "#2E64D2FF", 1)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(7) }
                    setOnClickListener {
                        dismissInternal()
                        onSelect(action)
                    }
                }
                val pill = TextView(context).apply {
                    text = badge
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = roundedBg(badgeBg, 10)
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(10) }
                }
                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                textCol.addView(TextView(context).apply {
                    text = title
                    setTextColor("#FFFFFF".toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                })
                if (subtitle.isNotBlank()) {
                    textCol.addView(TextView(context).apply {
                        text = subtitle
                        setTextColor("#B3AEAEB2".toColorInt())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        maxLines = 1
                    })
                }
                row.addView(pill)
                row.addView(textCol)
                resultsCol.addView(row)
            }

            fun renderResults() {
                resultsCol.removeAllViews()
                val q = queryText.trim().lowercase()
                var count = 0

                if (activeFilter == OmniFilter.ALL || activeFilter == OmniFilter.FLOWS) {
                    flows.filter { f ->
                        f.enabled && (q.isEmpty() || f.name.lowercase().contains(q) || f.trigger.lowercase().contains(q))
                    }.take(10).forEach { flow ->
                        addRow(
                            badge = flow.trigger.ifBlank { "FLOW" },
                            title = flow.name,
                            subtitle = "${flow.steps.size} chained steps · ${flow.description.ifBlank { "Mystx Flow" }}",
                            badgeBg = "#1F6F82",
                            action = OmniAction.RunFlow(flow)
                        )
                        count++
                    }
                }

                if (activeFilter == OmniFilter.ALL || activeFilter == OmniFilter.AI) {
                    commands.filter { c ->
                        c.enabled && (q.isEmpty() || c.trigger.lowercase().contains(q) || c.name.lowercase().contains(q))
                    }.take(16).forEach { cmd ->
                        addRow(
                            badge = cmd.trigger,
                            title = cmd.name.ifBlank { cmd.trigger },
                            subtitle = cmd.promptTemplate.take(56),
                            badgeBg = "#0A84FF",
                            action = OmniAction.RunAiCommand(cmd)
                        )
                        count++
                    }
                }

                if (activeFilter == OmniFilter.ALL || activeFilter == OmniFilter.VAULT) {
                    vaultItems.filter { v ->
                        q.isEmpty() || v.label.lowercase().contains(q) || v.tag.lowercase().contains(q) || v.value.lowercase().contains(q)
                    }.take(12).forEach { item ->
                        addRow(
                            badge = item.tag,
                            title = item.label,
                            subtitle = item.value.take(48),
                            badgeBg = "#145365",
                            action = OmniAction.InsertVaultItem(item)
                        )
                        count++
                    }
                }

                if (activeFilter == OmniFilter.ALL || activeFilter == OmniFilter.POWER) {
                    powerActions.filter { p ->
                        q.isEmpty() || p.label.lowercase().contains(q) || p.key.lowercase().contains(q)
                    }.forEach { p ->
                        addRow(
                            badge = "⚡",
                            title = p.label,
                            subtitle = "Instant local action",
                            badgeBg = "#0E4C5C",
                            action = p
                        )
                        count++
                    }
                }

                if (count == 0) {
                    resultsCol.addView(TextView(context).apply {
                        text = context.getString(com.mystx.app.R.string.overlay_omni_no_matches)
                        setTextColor("#99AEAEB2".toColorInt())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        gravity = Gravity.CENTER
                        setPadding(dp(12), dp(28), dp(12), dp(28))
                    })
                }
            }

            fun refreshFilters() {
                filterButtons.forEach { (f, tv) ->
                    val sel = f == activeFilter
                    tv.background = roundedBg(
                        if (sel) "#0A84FF" else "#802C2C2E",
                        12,
                        if (sel) "#64D2FF" else "#3364D2FF",
                        1
                    )
                    tv.setTextColor(if (sel) Color.WHITE else "#AEAEB2".toColorInt())
                }
            }

            OmniFilter.entries.forEach { f ->
                val tv = TextView(context).apply {
                    text = f.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(11), dp(6), dp(11), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) }
                    setOnClickListener {
                        activeFilter = f
                        refreshFilters()
                        renderResults()
                    }
                }
                filterButtons[f] = tv
                filterRow.addView(tv)
            }
            refreshFilters()
            filterScroll.addView(filterRow)
            card.addView(filterScroll)
            card.addView(resultsScroll)

            searchInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    queryText = s?.toString().orEmpty()
                    renderResults()
                }
                override fun afterTextChanged(s: Editable?) {}
            })

            renderResults()

            val dm = context.resources.displayMetrics
            val cardWidth = (dm.widthPixels * 0.92f).toInt().coerceAtMost(dp(440))
            backdrop.addView(
                card,
                FrameLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = dp(64)
                }
            )

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    backdrop.setOnApplyWindowInsetsListener { view, insets ->
                        val bottom = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
                        view.setPadding(0, 0, 0, bottom)
                        insets
                    }
                } else {
                    // WindowInsets.Type.ime() was added in API 30.
                    @Suppress("DEPRECATION")
                    softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                }
            }

            try {
                manager.addView(backdrop, lp)
                card.alpha = 0f
                card.scaleX = .96f
                card.scaleY = .96f
                card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200L).start()
                rootView = backdrop
                searchInput.requestFocus()
            } catch (_: Throwable) {
                rootView = null
            }
        }
    }
}
