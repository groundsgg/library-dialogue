package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.text.LocaleContext
import java.util.concurrent.CompletionStage

interface DialogueHandle {
    /**
     * Submits a stamped host input. Missing Select/Confirm stamps return INVALID without mutation.
     * Queue admission may return BUSY first; an inactive owner returns ENDED.
     */
    fun submit(input: DialogueInput): CompletionStage<InputResult>

    /**
     * Corrects the current locale without repeating node effects. UPDATED waits for the bounded
     * renderer acknowledgement of this request's explicit corrected publication; the snapshot may
     * change earlier and may progress again before completion. Coalescing renderers may acknowledge
     * a later corrected view. A higher accepted revision supersedes this request as STALE; a stop
     * that wins first returns ENDED. Current replacement failure completes exceptionally, while an
     * obsolete replacement failure returns STALE. Existing provider deadlines remain independent.
     */
    fun refreshLocale(locale: LocaleContext): CompletionStage<RefreshResult>

    fun updatePreferences(preferences: PresentationPreferences): CompletionStage<Void>

    fun snapshot(): DialogueView

    fun stop(reason: DialogueEndReason): CompletionStage<DialogueEnd>

    fun completion(): CompletionStage<DialogueEnd>
}
