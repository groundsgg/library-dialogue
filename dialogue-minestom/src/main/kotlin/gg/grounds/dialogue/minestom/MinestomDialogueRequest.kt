package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.definition.ArgumentValue
import gg.grounds.dialogue.core.port.ActorPort
import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.core.text.LocaleContext
import gg.grounds.dialogue.core.validation.ValidatedDialogue
import gg.grounds.dialogue.minestom.input.InputProfile
import java.util.function.Supplier
import net.minestom.server.entity.Player

@JvmSuppressWildcards
public class MinestomDialogueRequest
@JvmOverloads
constructor(
    @get:JvmName("requestId") public val requestId: String,
    @get:JvmName("player") public val player: Player,
    @get:JvmName("hostGeneration") public val hostGeneration: Long,
    @get:JvmName("content") public val content: ValidatedDialogue,
    @get:JvmName("services") public val services: DialogueServices,
    context: Map<String, ArgumentValue>,
    @get:JvmName("locale") public val locale: LocaleContext,
    @get:JvmName("preferences") public val preferences: PresentationPreferences,
    speakers: Map<String, MinestomSpeakerBinding>,
    @get:JvmName("actors") public val actors: ActorPort?,
    @get:JvmName("controls") public val controls: InputProfile,
    @get:JvmName("openingImpulse") public val openingImpulse: Long,
    @get:JvmName("speechListener")
    public val speechListener: MinestomDialogueSpeechListener =
        MinestomDialogueSpeechListener.NO_OP,
) {
    private class NameplateHooks(
        val hide: Supplier<AutoCloseable?>?,
        val motion: SceneNameplateMotion?,
    )

    // Written only by the extended constructor, before the request can escape.
    private var nameplateHooks: NameplateHooks? = null

    /**
     * Optional connection-specific hide acquisition for the native heading fallback. Invoked on the
     * native scheduler inside the first heading bundle; null refuses without side effects. The
     * returned idempotent lease is restored after panel retirement and owned through cleanup. A
     * thrown acquisition/close failure joins native write/cleanup failure respectively.
     */
    @get:JvmName("hideSceneNameplate")
    public val hideSceneNameplate: Supplier<AutoCloseable?>?
        get() = nameplateHooks?.hide

    /** Optional borrowed scene-label motion; null retains the ordinary native speaker heading. */
    @get:JvmName("sceneNameplateMotion")
    public val sceneNameplateMotion: SceneNameplateMotion?
        get() = nameplateHooks?.motion

    /**
     * Adds borrowed native nameplate hooks without changing the original request overloads.
     * Omitting the speech listener keeps the same no-op default as the original constructor. Hooks
     * are excluded from request value identity, as is the existing speech listener. All
     * context/speaker copies and start-identity checks are shared with the original constructor.
     */
    public constructor(
        requestId: String,
        player: Player,
        hostGeneration: Long,
        content: ValidatedDialogue,
        services: DialogueServices,
        context: Map<String, ArgumentValue>,
        locale: LocaleContext,
        preferences: PresentationPreferences,
        speakers: Map<String, MinestomSpeakerBinding>,
        actors: ActorPort?,
        controls: InputProfile,
        openingImpulse: Long,
        speechListener: MinestomDialogueSpeechListener = MinestomDialogueSpeechListener.NO_OP,
        hideSceneNameplate: Supplier<AutoCloseable?>? = null,
        sceneNameplateMotion: SceneNameplateMotion? = null,
    ) : this(
        requestId,
        player,
        hostGeneration,
        content,
        services,
        context,
        locale,
        preferences,
        speakers,
        actors,
        controls,
        openingImpulse,
        speechListener,
    ) {
        nameplateHooks = NameplateHooks(hideSceneNameplate, sceneNameplateMotion)
    }

    @get:JvmName("context")
    public val context: Map<String, ArgumentValue> = java.util.Map.copyOf(context)

    @get:JvmName("speakers")
    public val speakers: Map<String, MinestomSpeakerBinding> = java.util.Map.copyOf(speakers)

    init {
        require(requestId.isNotBlank() && hostGeneration >= 0 && openingImpulse >= 0) {
            "Invalid start identity"
        }
    }

    override fun equals(other: Any?): Boolean =
        other is MinestomDialogueRequest &&
            requestId == other.requestId &&
            player == other.player &&
            hostGeneration == other.hostGeneration &&
            content == other.content &&
            services == other.services &&
            context == other.context &&
            locale == other.locale &&
            preferences == other.preferences &&
            speakers == other.speakers &&
            actors == other.actors &&
            controls == other.controls &&
            openingImpulse == other.openingImpulse

    override fun hashCode(): Int {
        var hash = requestId.hashCode()
        hash = 31 * hash + player.hashCode()
        hash = 31 * hash + hostGeneration.hashCode()
        hash = 31 * hash + content.hashCode()
        hash = 31 * hash + services.hashCode()
        hash = 31 * hash + context.hashCode()
        hash = 31 * hash + locale.hashCode()
        hash = 31 * hash + preferences.hashCode()
        hash = 31 * hash + speakers.hashCode()
        hash = 31 * hash + (actors?.hashCode() ?: 0)
        hash = 31 * hash + controls.hashCode()
        hash = 31 * hash + openingImpulse.hashCode()
        return hash
    }

    override fun toString(): String =
        "MinestomDialogueRequest[requestId=$requestId, player=$player, hostGeneration=$hostGeneration, content=$content, services=$services, context=$context, locale=$locale, preferences=$preferences, speakers=$speakers, actors=$actors, controls=$controls, openingImpulse=$openingImpulse]"
}
