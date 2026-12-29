package com.murrscribe.feature.floating

/**
 * Adapted from HumType's `DestinationGuard` (MIT, see HUMTYPE-LICENSE.txt):
 * binds one dictation to the field it started in, and allows one insertion
 * there. The words go in at the cursor, so typing, a moved cursor, a
 * half-typed word or text the app does not expose never block it. Moving
 * to another field, window or app does.
 */
data class DestinationSnapshot(
    val packageName: String?,
    val windowId: Int,
    /** Identity of the focused view. Some apps rebuild the view while it stays in use. */
    val viewId: String?,
    /** Identity of the keyboard connection. Some apps restart it while the view stays. */
    val sessionId: Long,
    val protectedField: Boolean,
    val multiLine: Boolean,
)

class DestinationGuard {
    private var generation: Long = 0
    private var initialTarget: DestinationSnapshot? = null
    private var active = false
    private var spent = false

    /** Begin a new explicit recording or explicit insertion action. */
    @Synchronized
    fun bind(snapshot: DestinationSnapshot?): Long {
        generation++
        initialTarget = snapshot
        active = true
        spent = false
        return generation
    }

    /** Keep the result but require an explicit Insert (e.g. after partial speech). */
    @Synchronized
    fun requireExplicitInsert() {
        spent = true
    }

    @Synchronized
    fun cancel() {
        active = false
        spent = true
    }

    /** A changed destination still permits preserving the result; cancellation does not. */
    @Synchronized
    fun acceptsResult(gen: Long): Boolean = active && generation == gen

    /**
     * Call immediately before one platform commit. True spends this
     * binding's sole attempt, so an uncertain commit is never repeated.
     */
    @Synchronized
    fun claimCommit(gen: Long, current: DestinationSnapshot?): Boolean {
        if (!acceptsResult(gen) || spent || !eligible(initialTarget) || !eligible(current) ||
            !sameField(initialTarget!!, current!!)
        ) {
            return false
        }
        spent = true
        return true
    }

    @Synchronized
    fun target(): DestinationSnapshot? = initialTarget

    companion object {
        fun eligible(snapshot: DestinationSnapshot?): Boolean =
            snapshot != null && !snapshot.packageName.isNullOrEmpty() &&
                snapshot.windowId >= 0 && !snapshot.viewId.isNullOrEmpty() &&
                snapshot.sessionId > 0 && !snapshot.protectedField

        private fun sameField(first: DestinationSnapshot, second: DestinationSnapshot): Boolean =
            first.packageName == second.packageName && first.windowId == second.windowId &&
                (first.viewId == second.viewId || first.sessionId == second.sessionId)
    }
}
