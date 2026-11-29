package example

import gg.grounds.dialogue.core.port.ActorPort
import gg.grounds.dialogue.core.text.TextCatalog
import gg.grounds.dialogue.core.validation.HostCatalog
import gg.grounds.dialogue.core.validation.ValidatedDialogue
import gg.grounds.dialogue.minestom.MinestomSpeakerBinding
import gg.grounds.dialogue.minestom.asset.PackStateTracker
import gg.grounds.dialogue.minestom.render.DialoguePostEffects
import java.util.concurrent.CompletionStage
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Supplier
import net.minestom.server.entity.Player
import net.minestom.server.event.player.PlayerResourcePackStatusEvent
import net.minestom.server.instance.Instance

/** Standalone application backed by the dialogue library from the selected Maven repository. */
class DialogueDemo private constructor() {
    @JvmRecord
    data class DemoNpc(
        val binding: MinestomSpeakerBinding,
        val actors: Function<Player, out ActorPort?>,
        val wave: Function<Player, CompletionStage<Void>>,
        val close: Supplier<CompletionStage<Void>>,
        val forget: Consumer<Player>,
    )

    fun interface NpcFactory {
        fun spawn(instance: Instance): CompletionStage<DemoNpc>
    }

    companion object {
        // The application listener can run before the host's child event node.
        @JvmStatic
        fun refreshAfterPackStatus(
            tracker: PackStateTracker,
            event: PlayerResourcePackStatusEvent,
            refresh: Runnable,
        ) {
            tracker.observe(event.player, event.packUuid, event.status)
            refresh.run()
        }

        @JvmStatic
        fun main(args: Array<String>) {
            run(args, ::nativeAnchor, emptyMap(), DialoguePostEffects.unsupported())
        }

        @JvmStatic
        @Throws(Exception::class)
        fun run(
            args: Array<String>,
            factory: NpcFactory,
            packAssets: Map<String, ByteArray>,
            effects: DialoguePostEffects,
        ) = DialogueShowcase.run(args, factory, packAssets, effects)

        @JvmStatic
        fun nativeAnchor(world: Instance): CompletionStage<DemoNpc> =
            DialogueShowcase.nativeAnchor(world)

        @JvmStatic fun texts(): TextCatalog = DialogueShowcase.texts()

        @JvmStatic fun catalog(): HostCatalog = DialogueShowcase.catalog()

        @JvmStatic fun content(): ValidatedDialogue = DialogueShowcase.content()
    }
}
