package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.runtime.DialogueEndReason
import gg.grounds.dialogue.core.runtime.DialogueStartResult
import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.core.runtime.RefreshResult
import gg.grounds.dialogue.core.text.LocaleContext
import gg.grounds.dialogue.minestom.render.PresentationStatus
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Pending starts can be cancelled without waiting for a public runtime handle. */
public interface MinestomDialogueStart {
    /**
     * Observes startup acceptance or rejection without cancelling it. The built-in ticket returns a
     * shared observation; use cancel to terminate preparation or the accepted session.
     */
    public fun result(): CompletionStage<DialogueStartResult>

    /**
     * Requests cancellation even before a Core handle exists and observes native/Core cleanup. The
     * built-in ticket records its first reason, signals the Core token, then invokes native
     * cancellation: it does not promise scope invalidation before Core stop admission. Repeated
     * calls share cleanup observation; failure/timeout does not certify late-resource release.
     */
    public fun cancel(reason: DialogueEndReason): CompletionStage<Void>

    /**
     * Returns the latest presentation status without waiting for a frame or startup completion.
     * Status is a live observation and is not evidence that a particular input target is current.
     */
    public fun status(): PresentationStatus

    /**
     * The built-in host retains the latest preference intent during preparation and applies it
     * before its startup decision; coalesced observers follow that applied update. Later updates
     * forward to Core. Ended owners fail with CancellationException and the shared bound of 256
     * unsettled preference/locale observers fails admission with INTENT_LIMIT. The default
     * implementation fails with UnsupportedOperationException. Cancelling observation does not
     * cancel the ticket or its owned cleanup.
     */
    public fun updatePreferences(preferences: PresentationPreferences): CompletionStage<Void> =
        CompletableFuture.failedFuture(
            UnsupportedOperationException("Pending preferences unsupported")
        )

    /**
     * The built-in host retains the latest pending locale and forwards Core's typed result. An
     * undispatched superseded locale returns STALE. Locale completion follows its Core operation
     * independently of any preference result. Requested startup correction must be acknowledged
     * before the startup publication decision. Admission shares that decision's lock; later intents
     * are active updates even if public result callbacks have not run. Pending and in-flight
     * intents share the host's bound of 256 unsettled observers. A stopped owner returns ENDED.
     */
    public fun refreshLocale(locale: LocaleContext): CompletionStage<RefreshResult> =
        CompletableFuture.failedFuture(UnsupportedOperationException("Pending locale unsupported"))
}
