package example

import gg.grounds.dialogue.core.definition.DialogueBuilder
import gg.grounds.dialogue.core.definition.DialogueDefinition.End
import gg.grounds.dialogue.core.definition.DialogueDefinition.Message
import gg.grounds.dialogue.core.runtime.DialogueEndReason
import gg.grounds.dialogue.core.runtime.DialogueInput
import gg.grounds.dialogue.core.runtime.DialogueRuntime
import gg.grounds.dialogue.core.runtime.DialogueStartResult
import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.core.runtime.RuntimeOptions
import gg.grounds.dialogue.core.text.LocaleContext
import gg.grounds.dialogue.core.text.TextCatalog
import gg.grounds.dialogue.core.text.TextResolver
import gg.grounds.dialogue.core.validation.DialogueValidator
import gg.grounds.dialogue.core.validation.HostCatalog
import gg.grounds.dialogue.core.validation.ValidationLimits
import gg.grounds.dialogue.minestom.DialogueServices
import gg.grounds.dialogue.minestom.MinestomDialogueHost
import gg.grounds.dialogue.minestom.MinestomDialogueOptions
import gg.grounds.dialogue.minestom.MinestomDialogueRequest
import gg.grounds.dialogue.minestom.MinestomDialogueStart
import gg.grounds.dialogue.minestom.asset.AssetBundle
import gg.grounds.dialogue.minestom.asset.MinecraftPackProfile
import gg.grounds.dialogue.minestom.channel.LocalOutputChannels
import gg.grounds.dialogue.minestom.input.InputProfile
import gg.grounds.dialogue.presentation.DialoguePresenter
import gg.grounds.dialogue.presentation.UiLabelSource
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.Collections
import java.util.HexFormat
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import net.minestom.server.Auth
import net.minestom.server.MinecraftServer
import net.minestom.server.command.builder.Command
import net.minestom.server.coordinate.Pos
import net.minestom.server.entity.Player
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent
import net.minestom.server.event.player.PlayerDisconnectEvent
import net.minestom.server.instance.Instance
import net.minestom.server.instance.LightingChunk
import net.minestom.server.instance.block.Block
import net.minestom.server.network.ConnectionState
import net.minestom.server.network.packet.server.SendablePacket
import net.minestom.server.network.packet.server.play.SystemChatPacket
import net.minestom.server.network.player.GameProfile
import net.minestom.server.network.player.PlayerConnection

/** A complete packless public-SDK application. Graphics and pack hosting belong to the showcase. */
object MinimalDialogueDemo {
    @JvmStatic
    fun main(args: Array<String>) {
        val usage = "Usage: MinimalDialogueDemo [--help|-h|--smoke]"
        require(args.all { it in setOf("--help", "-h", "--smoke") }) {
            "Unknown argument. $usage"
        }
        if (args.any { it == "--help" || it == "-h" }) {
            println(usage)
            return
        }
        val smoke = "--smoke" in args
        require(System.getProperty("dialogue.profile", "public-26.2") == "public-26.2") {
            "Minimal entry requires the public-26.2 profile"
        }
        val profile = MinecraftPackProfile.public262()
        require(MinecraftServer.PROTOCOL_VERSION == profile.protocol) {
            "Minimal entry requires the public-26.2 runtime"
        }
        val assets = AssetBundle.loadDefault(profile)
        System.setProperty("minestom.shutdown-on-signal", "false")
        val server = MinecraftServer.init(Auth.Offline())
        var app: Application? = null
        try {
            val world = MinecraftServer.getInstanceManager().createInstanceContainer()
            world.setChunkSupplier(::LightingChunk)
            world.time = 6000
            checkNotNull(world.defaultClock()).pause()
            world.setGenerator { it.modifier().fillHeight(0, 40, Block.GRASS_BLOCK) }
            val running = Application(world, assets)
            app = running
            Runtime.getRuntime().addShutdownHook(Thread(running::close, "dialogue-minimal-cleanup"))
            val events = MinecraftServer.getGlobalEventHandler()
            events.addListener(AsyncPlayerConfigurationEvent::class.java) { event ->
                event.spawningInstance = world
                event.player.respawnPoint = Pos(0.0, 40.0, 4.0, 180f, 0f)
            }
            events.addListener(PlayerDisconnectEvent::class.java) { event ->
                running.tickets.remove(event.player)
            }
            val dialogue = Command("dialogue")
            dialogue.setDefaultExecutor { sender, _ ->
                if (sender is Player) running.start(sender)
            }
            val cancel = Command("cancel")
            cancel.setDefaultExecutor { sender, _ ->
                if (sender is Player) running.tickets[sender]?.cancel(DialogueEndReason.CANCELLED)
            }
            MinecraftServer.getCommandManager().register(dialogue, cancel)
            server.start("127.0.0.1", if (smoke) 0 else Integer.getInteger("dialogue.port", 25578))
            println(
                "Minimal dialogue started successfully (marker=DIALOGUE_MINIMAL_READY, protocol=${MinecraftServer.PROTOCOL_VERSION}, port=${MinecraftServer.getServer().port})"
            )
            if (smoke) {
                running.smoke()
                println(
                    "Minimal dialogue smoke completed successfully (marker=DIALOGUE_MINIMAL_SMOKE_OK, surface=chat)"
                )
                running.close()
            }
        } catch (error: Throwable) {
            try {
                app?.close() ?: MinecraftServer.stopCleanly()
            } catch (cleanup: Throwable) {
                error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    private class Application(val world: Instance, assets: AssetBundle) {
        private val texts =
            TextCatalog(mapOf("en" to mapOf("hello" to "Welcome! Click Continue to finish.")))
        private val content =
            checkNotNull(
                DialogueValidator()
                    .validate(
                        DialogueBuilder.dialogue("minimal:hello")
                            .node("start", Message("guide", "hello", null, emptyList(), "end"))
                            .node("end", End("completed"))
                            .build(),
                        texts,
                        HostCatalog(
                            "minimal-v1",
                            setOf("guide"),
                            emptyMap(),
                            emptyMap(),
                            emptySet(),
                            emptySet(),
                            false,
                        ),
                        ValidationLimits.defaults(),
                    )
                    .validated
            )
        private val host =
            MinestomDialogueHost(
                MinestomDialogueOptions(
                    RuntimeOptions.Budgets(
                        Duration.ofSeconds(2),
                        Duration.ofSeconds(5),
                        Duration.ofSeconds(10),
                        Duration.ofSeconds(30),
                    ),
                    assets.profile,
                    assets,
                    LocalOutputChannels(
                        { player, component ->
                            player.sendActionBar(component)
                            CompletableFuture.completedFuture(null)
                        },
                        false,
                        { _, _ ->
                            CompletableFuture.failedFuture(
                                UnsupportedOperationException("No post effects")
                            )
                        },
                    ),
                    UiLabelSource.defaults(),
                    Duration.ofMillis(600),
                )
            )
        val tickets = Collections.synchronizedMap(IdentityHashMap<Player, MinestomDialogueStart>())
        private val stopped = AtomicBoolean()

        // The ticket owns preparation too; retain it until completion, cancellation or disconnect.
        fun start(player: Player): MinestomDialogueStart {
            val ticket =
                host.begin(
                    MinestomDialogueRequest(
                        UUID.randomUUID().toString(),
                        player,
                        1,
                        content,
                        DialogueServices(
                            "minimal-v1",
                            emptyMap(),
                            emptyMap(),
                            null,
                            TextResolver.catalogue(texts, "en"),
                            emptySet(),
                        ),
                        emptyMap(),
                        LocaleContext("en", 0, "en"),
                        PresentationPreferences(surfaceKey = "chat"),
                        emptyMap(),
                        null,
                        InputProfile.defaults(),
                        0,
                    )
                )
            tickets[player] = ticket
            ticket.result().whenComplete { result, error ->
                when {
                    error != null -> {
                        tickets.remove(player, ticket)
                        player.sendMessage("Dialogue failed: ${error.message}")
                    }
                    result is DialogueStartResult.Rejected -> {
                        tickets.remove(player, ticket)
                        player.sendMessage("Dialogue rejected: ${result.code}")
                    }
                    result is DialogueStartResult.Started ->
                        result.handle.completion().whenComplete { _, _ ->
                            tickets.remove(player, ticket)
                        }
                }
            }
            return ticket
        }

        fun close() {
            if (!stopped.compareAndSet(false, true)) return
            try {
                host.closeAsync().toCompletableFuture().get(35, TimeUnit.SECONDS)
                tickets.clear()
                println(
                    "Minimal dialogue resources closed successfully (marker=DIALOGUE_MINIMAL_RESOURCES_CLOSED, owner=application)"
                )
            } finally {
                MinecraftServer.stopCleanly()
            }
        }

        // Headless verification uses the same start function as /dialogue, with no pack readiness.
        fun smoke() {
            val chats = AtomicInteger()
            val connection =
                object : PlayerConnection() {
                    override fun sendPacket(packet: SendablePacket) {
                        if (
                            SendablePacket.extractServerPacket(ConnectionState.PLAY, packet)
                                is SystemChatPacket
                        )
                            chats.incrementAndGet()
                    }

                    override fun getRemoteAddress(): SocketAddress = InetSocketAddress(0)
                }
            val player = Player(connection, GameProfile(UUID.randomUUID(), "minimal-smoke"))
            try {
                player.setInstance(world, Pos(0.0, 40.0, 4.0, 180f, 0f)).get(5, TimeUnit.SECONDS)
                val ticket = start(player)
                val result = ticket.result().toCompletableFuture().get(5, TimeUnit.SECONDS)
                check(result is DialogueStartResult.Started) {
                    "Minimal dialogue did not start: $result"
                }
                check(ticket.status().effectiveSurface == "chat" && chats.get() == 1) {
                    "Expected one semantic chat section"
                }
                val handle = result.handle
                val view = handle.snapshot()
                handle
                    .submit(
                        DialogueInput.Confirm(
                            DialogueInput.InputStamp(view.sessionId, view.renderRevision, 1),
                            null,
                        )
                    )
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS)
                check(
                    handle.completion().toCompletableFuture().get(5, TimeUnit.SECONDS).reason ==
                        DialogueEndReason.COMPLETED
                )
                for ((module, type) in
                    mapOf(
                        "dialogue-core" to DialogueRuntime::class.java,
                        "dialogue-presentation" to DialoguePresenter::class.java,
                        "dialogue-minestom" to MinestomDialogueHost::class.java,
                    )) {
                    val file = Path.of(type.protectionDomain.codeSource.location.toURI())
                    check(file.fileName.toString().endsWith(".jar")) { "Expected Maven JAR" }
                    val hash =
                        HexFormat.of()
                            .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                    .digest(Files.readAllBytes(file))
                            )
                    println("CONSUMER_JAR $module sha256=$hash")
                }
            } finally {
                player.remove()
            }
        }
    }
}
