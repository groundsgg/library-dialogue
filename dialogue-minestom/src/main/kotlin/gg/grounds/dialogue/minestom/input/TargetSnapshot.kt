package gg.grounds.dialogue.minestom.input

import gg.grounds.dialogue.presentation.WidgetFrame
import java.util.Collections
import java.util.HashMap
import java.util.UUID

public class TargetSnapshot(
    /** Session identity associated with this snapshot. */
    @get:JvmName("sessionId") public val sessionId: UUID,
    /** Render revision associated with the issued targets. */
    @get:JvmName("renderRevision") public val renderRevision: Long,
    /** Node-visit identity associated with the issued targets. */
    @get:JvmName("nodeVisitId") public val nodeVisitId: Long,
    /** Surface generation associated with this snapshot. */
    @get:JvmName("surfaceGeneration") public val surfaceGeneration: Long,
    choices: Map<String, WidgetFrame.Rect>,
    /** State revision of the targets; the five-argument legacy constructor defaults to -1. */
    @get:JvmName("stateRevision") public val stateRevision: Long,
    navigation: Map<WidgetFrame.NavigationDirection, WidgetFrame.NavigationButton>,
) {
    /** Unmodifiable choice-ID map of issued hit bounds. */
    @get:JvmName("choices")
    public val choices: Map<String, WidgetFrame.Rect> =
        Collections.unmodifiableMap(HashMap(choices))
    /** Unmodifiable snapshot of issued navigation offers by direction. */
    @get:JvmName("navigation")
    public val navigation: Map<WidgetFrame.NavigationDirection, WidgetFrame.NavigationButton> =
        Collections.unmodifiableMap(HashMap(navigation))

    public constructor(
        sessionId: UUID,
        renderRevision: Long,
        nodeVisitId: Long,
        surfaceGeneration: Long,
        choices: Map<String, WidgetFrame.Rect>,
        stateRevision: Long,
    ) : this(
        sessionId,
        renderRevision,
        nodeVisitId,
        surfaceGeneration,
        choices,
        stateRevision,
        emptyMap(),
    )

    public constructor(
        sessionId: UUID,
        renderRevision: Long,
        nodeVisitId: Long,
        surfaceGeneration: Long,
        choices: Map<String, WidgetFrame.Rect>,
    ) : this(sessionId, renderRevision, nodeVisitId, surfaceGeneration, choices, -1)

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is TargetSnapshot &&
                sessionId == other.sessionId &&
                renderRevision == other.renderRevision &&
                nodeVisitId == other.nodeVisitId &&
                surfaceGeneration == other.surfaceGeneration &&
                choices == other.choices &&
                stateRevision == other.stateRevision &&
                navigation == other.navigation)

    override fun hashCode(): Int {
        var result = sessionId.hashCode()
        result = 31 * result + renderRevision.hashCode()
        result = 31 * result + nodeVisitId.hashCode()
        result = 31 * result + surfaceGeneration.hashCode()
        result = 31 * result + choices.hashCode()
        result = 31 * result + stateRevision.hashCode()
        return 31 * result + navigation.hashCode()
    }

    override fun toString(): String =
        "TargetSnapshot[sessionId=$sessionId, renderRevision=$renderRevision, " +
            "nodeVisitId=$nodeVisitId, surfaceGeneration=$surfaceGeneration, choices=$choices, " +
            "stateRevision=$stateRevision, navigation=$navigation]"

    @JvmRecord
    public data class Target(
        val sessionId: UUID,
        val renderRevision: Long,
        val nodeVisitId: Long,
        val surfaceGeneration: Long,
        val choiceId: String?,
    )
}
