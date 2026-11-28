package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.text.LocaleContext
import java.util.concurrent.CompletionStage

public interface DialogueHandle {
    /**
     * Admits ordinary inputs to the bounded owner queue: a full queue may return BUSY before
     * freshness checks, and an inactive owner returns ENDED. Select/Confirm require the current
     * session/render revision and an impulse newer than the opening/last consumed one; missing
     * stamps return INVALID without consuming an impulse. Cancel requires a nonnull reason,
     * otherwise this call throws synchronously. It bypasses queue admission and the active check,
     * calls stop and immediately returns ACCEPTED, even after the session ended. That result proves
     * neither active admission nor completed cleanup; observe stop/completion for cleanup. Ordinary
     * ACCEPTED results do not acknowledge renderer output. Cancelling observation does not stop the
     * session.
     */
    public fun submit(input: DialogueInput): CompletionStage<InputResult>

    /**
     * Corrects the current locale without repeating node effects. UPDATED waits for the bounded
     * renderer acknowledgement of this request's explicit corrected publication; the snapshot may
     * change earlier and may progress again before completion. Coalescing renderers may acknowledge
     * a later corrected view. A higher accepted revision supersedes this request as STALE; a stop
     * that wins first returns ENDED. Current replacement failure completes exceptionally, while an
     * obsolete replacement failure returns STALE. Existing provider deadlines remain independent.
     */
    public fun refreshLocale(locale: LocaleContext): CompletionStage<RefreshResult>

    /**
     * Reconfigures presentation without redispatching node effects. Successful completion follows
     * the bounded reconfiguration and subsequent frame acknowledgement; snapshots may change
     * earlier. A superseded update fails with CancellationException. ReconfigurationRejected
     * retains the reported active preferences (or the prior ones); uncertain handoff failure stops
     * the session. An ended session fails the stage. Cancelling observation does not cancel owned
     * cleanup.
     */
    public fun updatePreferences(preferences: PresentationPreferences): CompletionStage<Void>

    /**
     * Returns the latest immutable semantic view without waiting for output acknowledgement. Read a
     * fresh view when stamping input; render and state revisions have separate purposes. A snapshot
     * is observation and neither keeps the session active nor owns its resources.
     */
    public fun snapshot(): DialogueView

    /**
     * Requests terminal shutdown; the first admitted stop reason wins. Repeated calls share the
     * completion observation. Successful completion confirms owned cleanup, including late
     * acquisitions; exceptional completion or a cleanup deadline does not prove that all resources
     * were released. Keep the host scheduler and borrowed services alive until cleanup has settled.
     */
    public fun stop(reason: DialogueEndReason): CompletionStage<DialogueEnd>

    /**
     * Observes terminal completion and cleanup without requesting stop. The same observation is
     * returned by stop; cancelling a derived future does not cancel the session or release
     * resources. Cleanup failure completes exceptionally rather than returning a successful
     * DialogueEnd.
     */
    public fun completion(): CompletionStage<DialogueEnd>
}
