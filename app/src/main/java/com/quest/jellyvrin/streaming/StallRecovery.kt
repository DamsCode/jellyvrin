package com.quest.jellyvrin.streaming

/**
 * What to do when a film sits on "Loading" without failing (after a jump, or at the start): the request for the data has
 * probably hung, and asking again often gets it going. Kept apart from the player so that it can be tried on plain numbers.
 *
 * After [RETRY_AFTER_S] seconds of waiting the player is told to jump again to where it is, which sends a new request;
 * after another [RETRY_AFTER_S] seconds, and again, the film is loaded afresh at the same place; after [MAX_RETRIES] tries it
 * is left alone, with the diagnostic on the player bar saying how far it got.
 */
object StallRecovery {
    const val RETRY_AFTER_S = 15L
    const val MAX_RETRIES = 3

    enum class Action { NONE, SEEK_AGAIN, LOAD_AGAIN }

    /**
     * The next step for a film that has been waiting [stuckSeconds] with [retries] tries made already. Nothing while the
     * viewer has paused (the film is not meant to be loading).
     */
    fun next(stuckSeconds: Long, retries: Int, wantsToPlay: Boolean): Action {
        if (!wantsToPlay || retries >= MAX_RETRIES) return Action.NONE
        if (stuckSeconds < RETRY_AFTER_S * (retries + 1)) return Action.NONE
        return if (retries == 0) Action.SEEK_AGAIN else Action.LOAD_AGAIN
    }
}
