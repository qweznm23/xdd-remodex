package com.remodex.mobile.services

import com.remodex.mobile.core.model.CodexRateLimitBucket
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.core.model.accountWeeklyQuota

/** Caller synchronizes on this guard while publishing state, including connection resets and pushes. */
internal class RateLimitRefreshGuard(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private var lastActivityMs: Long? = null
    class PendingSwitch(val operationId: String, val profile: String)
    var pendingSwitch: PendingSwitch? = null
        private set
    class Ticket(val generation: Long, val previousActivityMs: Long?, val verification: PendingSwitch?) {
        // Only retain updates received after this particular read began.
        var pushedBuckets = emptyList<CodexRateLimitBucket>()
    }
    private var active: Ticket? = null
    fun begin(generation: Long, force: Boolean = false): Ticket? {
        if (active?.generation == generation) return null
        val now = clockMs()
        val interval = if (pendingSwitch == null) 5 * 60_000L else 30_000L
        if (!force && lastActivityMs?.let { now - it < interval } == true) return null
        return Ticket(generation, lastActivityMs, pendingSwitch).also {
            active = it
            lastActivityMs = now
        }
    }

    // The relay can keep the phone connected throughout a Codex restart. Only the bridge's
    // verified result for this specific switch can resume reads on the same connection.
    fun confirmSwitch(result: Map<String, JSONValue>, ticket: Ticket? = null): Boolean {
        val pending = pendingSwitch ?: return false
        if (ticket != null && (active !== ticket || ticket.verification !== pending)) return false
        if (result["status"]?.stringValue != "available" || result["restartStatus"]?.stringValue != "ready" ||
            result["operationId"]?.stringValue != pending.operationId ||
            result["selectedProfile"]?.stringValue != pending.profile
        ) return false
        pendingSwitch = null
        // A profile-list response from Settings supersedes any concurrent fallback verification.
        active = ticket
        lastActivityMs = if (ticket != null) clockMs() else null
        return true
    }
    fun isCurrent(ticket: Ticket, generation: Long) = active === ticket && ticket.generation == generation
    fun pushed(buckets: List<CodexRateLimitBucket>) {
        active?.let { it.pushedBuckets = RateLimitPayloadCodec.mergeRateLimitBuckets(it.pushedBuckets, buckets) }
        if (accountWeeklyQuota(buckets) != null) lastActivityMs = clockMs()
    }

    fun cancel(ticket: Ticket) {
        if (active === ticket && accountWeeklyQuota(ticket.pushedBuckets) == null) lastActivityMs = ticket.previousActivityMs
    }

    fun finish(ticket: Ticket) { if (active === ticket) active = null }
    fun reset(switch: PendingSwitch? = null) {
        active = null
        lastActivityMs = null
        pendingSwitch = switch
    }
}
