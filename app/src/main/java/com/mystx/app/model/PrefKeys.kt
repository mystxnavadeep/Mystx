package com.mystx.app.model

object PrefKeys {
    const val NOTIFICATIONS_REQUESTED = "notifications_requested"
    const val ACCESS_CONSENT = "accessibility_consent_version"
    const val SHORTCUTS_ONLY_APPS = "accessibility_shortcuts_only_apps"
    const val ACCOUNT_SUGGESTIONS = "allow_visible_account_suggestions"
    const val PUSH_UPDATES = "firebase_updates_opt_in"
    const val SAVE_HISTORY = "save_history"
    const val USAGE_REPORTS = "usage_reports"
    const val ALLOW_SCREEN_CONTEXT = "allow_screen_context"
    const val PAUSE_TYPING = "pause_typing"
    const val EXCLUDED_APPS = "excluded_apps"
    const val WRITING_STYLE = "writing_style"
    const val PROVIDER_TYPE = "provider_type"
    const val GEMINI_MODEL = "model"
    const val SARVAM_MODEL = "sarvam_model"
    const val OPENCODE_MODEL = "opencode_model"
    const val GROQ_MODEL = "groq_model"
    const val BAI_MODEL = "bai_model"
    const val CUSTOM_MODEL = "custom_model"
    const val CUSTOM_ENDPOINT = "custom_endpoint"
    const val TEMPERATURE = "temperature"
    const val STRUCTURED_OUTPUT_DISABLED_AT = "structured_output_disabled_at"
    const val EXPLAIN_LANGUAGE = "explain_language"
    const val FAILOVER_ENABLED = "failover_enabled"
    const val FAILOVER_ORDER = "failover_order"
    const val DEFAULT_FAILOVER_ORDER = "gemini,sarvam,opencode,custom"
    const val APP_UI_STYLE = "app_ui_style"
    const val DEFAULT_UI_STYLE = "liquid_glass"
    const val AUTH_SKIPPED_GUEST = "auth_skipped_guest"
    const val QUICK_START_COMPLETED = "quick_start_completed"
    const val WALKTHROUGH_COMPLETED = "walkthrough_completed"

    // V4.0 Smart AI Router
    const val SMART_ROUTER_ENABLED = "smart_router_enabled"

    // V4.0 Mystx Edge (Keyboard-Free OCR Handle — strictly OCR only)
    const val EDGE_HANDLE_ENABLED = "edge_handle_enabled"
    const val EDGE_HANDLE_SIDE = "edge_handle_side" // "right" or "left"
    const val EDGE_HANDLE_Y_FRACTION = "edge_handle_y_fraction" // 0.15f .. 0.85f
    const val EDGE_HANDLE_SIZE = "edge_handle_size" // 0 = Compact, 1 = Medium, 2 = Tall
    const val EDGE_HANDLE_ALPHA = "edge_handle_alpha" // 0.15f .. 0.90f

    // V4.0 Super Lens OCR 2.0
    const val LENS_OCR_DEVANAGARI_ENABLED = "lens_ocr_devanagari_enabled"
    const val LENS_VISION_AI_ENABLED = "lens_vision_ai_enabled"
    const val LENS_DARK_MODE_BOOST = "lens_dark_mode_boost"

    // V4.0 Mystx Omni
    const val OMNI_DOUBLE_SLASH_ENABLED = "omni_double_slash_enabled"
}
