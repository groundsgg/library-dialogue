package example

import example.DialogueShowcase.Companion.content
import example.DialogueShowcase.Companion.texts
import gg.grounds.dialogue.core.port.ActionHandler
import gg.grounds.dialogue.core.port.ActorPort
import gg.grounds.dialogue.core.port.ConditionProvider
import gg.grounds.dialogue.core.runtime.DialogueEndReason
import gg.grounds.dialogue.core.runtime.DialogueHandle
import gg.grounds.dialogue.core.runtime.DialogueStartResult
import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.core.text.LocaleContext
import gg.grounds.dialogue.core.text.TextResolver
import gg.grounds.dialogue.minestom.DialogueServices
import gg.grounds.dialogue.minestom.MinestomDialogueRequest
import gg.grounds.dialogue.minestom.MinestomDialogueStart
import gg.grounds.dialogue.minestom.input.InputProfile
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicReference
import net.kyori.adventure.text.Component
import net.minestom.server.coordinate.Pos
import net.minestom.server.coordinate.Vec
import net.minestom.server.entity.Player
import net.minestom.server.instance.block.Block
import net.minestom.server.item.ItemStack
import net.minestom.server.item.Material
import net.minestom.server.timer.TaskSchedule
import net.minestom.server.utils.inventory.PlayerInventoryUtils

/** One player owns its preparation ticket, presentation preferences and test state. */
internal class ShowcaseSession(private val app: DialogueShowcase, val player: Player) {

    var locale = LocaleContext("en", 0, "en")
    var renderer = "hud"
    var controls = InputProfile.defaults()
    val effects = HashMap<String, String>()
    @Volatile var ticket: MinestomDialogueStart? = null
    @Volatile var handle: DialogueHandle? = null
    private var originalItems: InventorySnapshot? = null
    private var expectedItems: InventorySnapshot? = null
    private var itemMode: String? = null
    var packId: UUID? = app.pack.packId()
    var packStatus = "REQUESTED"
    var packTesting = false
    var restoreGraphics = false
    private var packOperation = 0L
    @Volatile var preparationProbe: DemoPreparationProbe? = null

    fun reply(message: String) {
        println("DEMO_LIFECYCLE: $message")
        if (player.isOnline) player.sendMessage(message)
    }

    fun changeInstance(direction: String): CompletionStage<Void> {
        val destination = if (direction == "home") app.world else app.lifecycleWorld()
        if (player.instance === destination) return CompletableFuture.completedFuture(null)
        // The host must detect the actual instance change.
        return player.setInstance(destination, Pos(0.0, 40.0, 4.0, 180f, 0f)).thenRun {
            reply(
                if (direction == "home") "Returned to the NPC world. /dialogue can start again."
                else "Moved to the stone test world. /instance home returns."
            )
        }
    }

    @Synchronized
    fun preparationTest(mode: String): CompletionStage<Void> {
        if (player.instance !== app.world) {
            return CompletableFuture.failedFuture(
                IllegalStateException("Use /instance home before a preparation test.")
            )
        }
        val actors =
            app.npc.actors.apply(player)
                ?: return CompletableFuture.failedFuture(
                    IllegalStateException("Preparation probe requires the personal-NPC demo.")
                )
        val previous = ticket
        return cancelForItems().thenCompose {
            startPreparationProbe(mode, actors, previous)
        }
    }

    @Synchronized
    private fun interruptPreparationProbe(
        mode: String,
        target: MinestomDialogueStart?,
    ): CompletionStage<Void> {
        if (target == null || ticket !== target || !player.isOnline) {
            return CompletableFuture.failedFuture(
                CancellationException("Preparation probe superseded")
            )
        }
        return when (mode) {
            "cancel" -> target.cancel(DialogueEndReason.CANCELLED)
            "instance" -> changeInstance("away")
            "disconnect" -> {
                player.kick(
                    Component.text("Preparation disconnect test. Reconnect after a few seconds.")
                )
                CompletableFuture.completedFuture(null)
            }
            else -> throw IllegalArgumentException("Unknown preparation probe")
        }
    }

    @Synchronized
    private fun startPreparationProbe(
        mode: String,
        actors: ActorPort,
        previous: MinestomDialogueStart?,
    ): CompletionStage<Void> {
        if (ticket !== previous) {
            return CompletableFuture.failedFuture(
                CancellationException("Preparation probe superseded")
            )
        }
        val owned = AtomicReference<MinestomDialogueStart>()
        val probe =
            DemoPreparationProbe(
                mode,
                actors,
                { interruptPreparationProbe(mode, owned.get()) },
                ::reply,
            )
        preparationProbe = probe
        val opening = begin(probe)
        val target = checkNotNull(ticket)
        owned.set(target)
        return opening
            .thenCompose { target.result() }
            .thenCompose { result ->
                if (
                    result !is DialogueStartResult.Rejected ||
                        result.code?.contains("CLEANUP") == true ||
                        !probe.validHandoff()
                ) {
                    return@thenCompose target.cancel(DialogueEndReason.CANCELLED).thenCompose {
                        CompletableFuture.failedFuture(
                            IllegalStateException("Preparation test FAIL: ${probe.status()}")
                        )
                    }
                }
                CompletableFuture.allOf(probe.closed, probe.interrupted).thenRun {
                    check(probe.passed()) { "Preparation test FAIL: ${probe.status()}" }
                    reply("Preparation test PASS: ${probe.status()}")
                }
            }
    }

    fun testPack(mode: String): CompletionStage<Void> {
        if (mode == "status") {
            val ready = app.host.packState().isReady(player, 1, app.assets.pin)
            val output = ticket?.status()?.effectiveSurface ?: "no dialogue"
            player.sendMessage(
                "Pack test: $packStatus; ready=$ready; requested=$renderer; output=$output"
            )
            return CompletableFuture.completedFuture(null)
        }
        val operation = ++packOperation
        packTesting = true
        restoreGraphics = mode == "restore"
        // Invalidate the removed pack's readiness before asking the presenter to fall back.
        app.host.packState().forget(player)
        packId?.let { player.removeResourcePacks(it) }
        packId = null
        packStatus = "REMOVED_BY_TEST"
        return refresh().thenRun {
            if (operation != packOperation) return@thenRun
            if (mode == "remove") {
                player.sendMessage(
                    "Demo pack removed; dialogue uses chat. /packtest restore reloads it."
                )
                return@thenRun
            }
            val requestedPack = UUID.randomUUID()
            packId = requestedPack
            packStatus = "REQUESTED"
            app.host.packState().expect(player, 1, requestedPack, app.assets.pin)
            player.sendResourcePacks(app.pack.request(requestedPack, mode == "fail"))
            player.sendMessage(
                if (mode == "fail") {
                    "Download-failure test requested (real HTTP 404). Allow it if prompted;" +
                        " /packtest status shows the result."
                } else {
                    "Original demo pack requested. Allow it if prompted; /packtest status shows readiness."
                }
            )
        }
    }

    fun cancelForItems(): CompletionStage<Void> =
        ticket?.cancel(DialogueEndReason.CANCELLED) ?: CompletableFuture.completedFuture(null)

    fun testItems(mode: String) {
        if (mode == "restore") {
            val saved = originalItems
            if (saved == null) {
                player.sendMessage("No saved test inventory.")
                return
            }
            saved.restore(player)
            originalItems = null
            expectedItems = null
            itemMode = null
            player.sendMessage("Original inventory, cursor and selected slot restored.")
            return
        }
        if (originalItems == null) originalItems = InventorySnapshot.capture(player)
        val inventory = player.inventory
        inventory.setItemStack(0, ItemStack.of(Material.GOLD_INGOT, 3))
        inventory.setItemStack(8, ItemStack.of(Material.DIAMOND, 7))
        inventory.setItemStack(
            2,
            if (mode == "offhand") ItemStack.AIR else ItemStack.of(Material.IRON_SWORD),
        )
        inventory.setItemStack(
            PlayerInventoryUtils.OFFHAND_SLOT,
            when (mode) {
                "offhand" -> ItemStack.of(Material.TORCH, 12)
                "shield" -> ItemStack.of(Material.SHIELD)
                else -> ItemStack.AIR
            },
        )
        player.setHeldItemSlot(2)
        expectedItems = InventorySnapshot.capture(player)
        itemMode = mode
        player.sendMessage(
            "Test items: $mode; selected slot 3. Open /dialogue, then /checkitems to end and compare." +
                " /testitems restore restores your original inventory."
        )
    }

    fun checkItems() {
        val expected = expectedItems
        if (expected == null) {
            player.sendMessage("First use /testitems main|offhand|shield.")
            return
        }
        val differences = expected.differences(player)
        player.sendMessage(
            if (differences.isEmpty())
                "Inventory check PASS ($itemMode): items, cursor and selected slot unchanged."
            else "Inventory check FAIL ($itemMode): changed $differences"
        )
    }

    private fun preferences() =
        PresentationPreferences(renderer, Duration.ofMillis(35), false, effects)

    fun begin(): CompletionStage<Void> = begin(app.npc.actors.apply(player))

    fun targetTest(): CompletionStage<Void> {
        if (player.instance !== app.world) {
            return CompletableFuture.failedFuture(
                IllegalStateException("Return with /instance home first")
            )
        }
        val pillars = intArrayOf(-3, 3)
        for (x in pillars) {
            if (!app.world.isChunkLoaded(Vec(x.toDouble(), 40.0, 2.0))) {
                return CompletableFuture.failedFuture(
                    IllegalStateException("Wait for the test area to load")
                )
            }
            for (y in 40 until 46) {
                val block = app.world.getBlock(x, y, 2)
                if (block !== Block.AIR && block !== Block.STONE) {
                    return CompletableFuture.failedFuture(
                        IllegalStateException("The test pillar location is occupied")
                    )
                }
            }
        }
        // Fixed obstacles remain available for repeated line-of-sight tests.
        for (x in pillars) {
            for (y in 40 until 46) app.world.setBlock(x, y, 2, Block.STONE)
        }
        renderer = "npc"
        player.sendMessage(
            "Target test: answer 2 is unavailable; side pillars block line of sight. /dialogue" +
                " opens normal content."
        )
        return begin(app.npc.actors.apply(player), targetTest = true)
    }

    @Synchronized
    fun begin(actors: ActorPort?, targetTest: Boolean = false): CompletionStage<Void> {
        handle = null
        val dialogue = content(targetTest)
        val action =
            object : ActionHandler {
                override fun execute(
                    request: ActionHandler.ActionRequest
                ): CompletionStage<ActionHandler.ActionResult> {
                    val result = CompletableFuture<ActionHandler.ActionResult>()
                    app.world
                        .scheduler()
                        .buildTask { result.complete(ActionHandler.ActionResult.SUCCESS) }
                        .delay(TaskSchedule.duration(Duration.ofSeconds(2)))
                        .schedule()
                    return result.minimalCompletionStage()
                }

                override fun reconcile(
                    reference: ActionHandler.ActionRef
                ): CompletionStage<ActionHandler.ActionStatus> =
                    CompletableFuture.completedFuture(ActionHandler.ActionStatus.UNAVAILABLE)
            }
        val conditions =
            if (targetTest) {
                mapOf(
                    "demo:unavailable" to
                        ConditionProvider {
                            CompletableFuture.completedFuture(
                                ConditionProvider.ConditionResult.UNAVAILABLE
                            )
                        }
                )
            } else {
                emptyMap()
            }
        val start =
            app.host.begin(
                MinestomDialogueRequest(
                    UUID.randomUUID().toString(),
                    player,
                    1,
                    dialogue,
                    DialogueServices(
                        "demo-v1",
                        conditions,
                        mapOf("demo:wait" to action),
                        null,
                        TextResolver.catalogue(texts(), "en"),
                        setOf("actor.gesture"),
                    ),
                    emptyMap(),
                    locale,
                    preferences(),
                    mapOf("mechanic" to app.npc.binding),
                    actors,
                    controls,
                    0,
                )
            )
        ticket = start
        return start.result().thenAccept { result ->
            if (ticket !== start) return@thenAccept
            when (result) {
                is DialogueStartResult.Started -> {
                    val active = result.handle
                    handle = active
                    active.completion().whenComplete { end, error ->
                        if (ticket === start) {
                            handle = null
                            if (error == null && end.reason == DialogueEndReason.OUT_OF_RANGE) {
                                val maxDistance = dialogue.definition.interaction.maxDistanceBlocks
                                player.sendMessage(
                                    "Dialogue ended: too far from the NPC (max $maxDistance" +
                                        " blocks). Move closer and use /dialogue again."
                                )
                            }
                        }
                    }
                    val status = start.status()
                    player.sendMessage(
                        "Dialogue: ${status.effectiveSurface} (requested ${status.requestedSurface})"
                    )
                }
                is DialogueStartResult.Rejected ->
                    player.sendMessage("Dialogue rejected: ${result.code}")
            }
        }
    }

    fun refresh(): CompletionStage<Void> {
        val current = ticket
        return if (
            current == null || (handle == null && current.result().toCompletableFuture().isDone)
        ) {
            CompletableFuture.completedFuture(null)
        } else {
            current.updatePreferences(preferences())
        }
    }

    private class InventorySnapshot(
        private val items: Array<ItemStack>,
        private val cursor: ItemStack,
        private val slot: Byte,
    ) {
        companion object {
            fun capture(player: Player): InventorySnapshot =
                InventorySnapshot(
                    player.inventory.itemStacks,
                    player.inventory.cursorItem,
                    player.heldSlot,
                )
        }

        fun restore(player: Player) {
            player.inventory.copyContents(items)
            player.inventory.cursorItem = cursor
            player.setHeldItemSlot(slot)
        }

        fun differences(player: Player): String {
            val differences = ArrayList<String>()
            if (!items.contentEquals(player.inventory.itemStacks))
                differences.add("inventory items")
            if (cursor != player.inventory.cursorItem) differences.add("cursor item")
            if (slot != player.heldSlot) {
                differences.add("selected slot (expected ${slot + 1}, got ${player.heldSlot + 1})")
            }
            return differences.joinToString(", ")
        }
    }
}
