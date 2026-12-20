package com.mystx.app.ui.billing

/** At most one local reward per matching shown ad attempt; not server-side ad verification. */
internal class RewardAttemptGuard {
    enum class Completion { IGNORED, SKIPPED, REWARDED }
    private data class Attempt(val id: Long, val placement: String, val loading: Boolean = false, val showing: Boolean = false)
    private var nextId = 0L
    private var active: Attempt? = null

    @Synchronized
    fun begin(placement: String): Long? {
        if (active != null || placement.isBlank()) return null
        val id = ++nextId
        active = Attempt(id, placement)
        return id
    }

    @Synchronized
    fun isCurrent(id: Long, placement: String): Boolean =
        active?.let { it.id == id && it.placement == placement } == true

    @Synchronized
    fun markLoading(id: Long, placement: String): Boolean {
        val attempt = active ?: return false
        if (attempt.id != id || attempt.placement != placement || attempt.loading) return false
        active = attempt.copy(loading = true)
        return true
    }

    @Synchronized
    fun markShowing(id: Long, placement: String): Boolean {
        val attempt = active ?: return false
        if (attempt.id != id || attempt.placement != placement || !attempt.loading || attempt.showing) return false
        active = attempt.copy(showing = true)
        return true
    }

    @Synchronized
    fun complete(id: Long, placement: String?, completed: Boolean): Completion {
        val attempt = active ?: return Completion.IGNORED
        if (attempt.id != id || attempt.placement != placement || !attempt.showing) return Completion.IGNORED
        active = null
        return if (completed) Completion.REWARDED else Completion.SKIPPED
    }

    @Synchronized
    fun fail(id: Long): Boolean {
        if (active?.id != id) return false
        active = null
        return true
    }

    @Synchronized
    fun cancel() { active = null }
}
