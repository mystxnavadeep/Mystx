package com.mystx.app.model

object PrefKeys {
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
    const val DEFAULT_UI_STYLE = "warm_editorial"
    const val AUTH_SKIPPED_GUEST = "auth_skipped_guest"
    const val QUICK_START_COMPLETED = "quick_start_completed"
    const val WALKTHROUGH_COMPLETED = "walkthrough_completed"
}
