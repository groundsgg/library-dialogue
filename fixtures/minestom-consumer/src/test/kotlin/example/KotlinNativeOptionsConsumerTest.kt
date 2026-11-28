package example

import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.minestom.HudOptions
import gg.grounds.dialogue.minestom.NativePreferences
import gg.grounds.dialogue.minestom.NativeSoundOptions
import gg.grounds.dialogue.minestom.NativeVisualOptions
import gg.grounds.dialogue.minestom.NpcPanelOptions
import gg.grounds.dialogue.presentation.LayoutProfile
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class KotlinNativeOptionsConsumerTest {
    @Test
    fun kotlinNamedValuesCopyFactoriesAndStaticMappersLinkAgainstPublishedJars() {
        val base =
            PresentationPreferences(
                surfaceKey = "npc",
                graphemeDelay = Duration.ofMillis(35),
                reducedMotion = true,
                effects = mapOf("consumer:extension" to "preserved"),
            )
        val visual =
            NativeVisualOptions(
                npcVerticalOffsetBlocks = 0.35,
                hideHud = false,
                vignette = true,
                npcBackdrop = true,
                npcEffectsFade = Duration.ofMillis(250),
            )
        val copied = visual.copy(hideHud = true)
        assertEquals(NativeVisualOptions(0.35, true, true, true, Duration.ofMillis(250)), copied)
        assertFalse(visual.hideHud)
        assertEquals(NativeVisualOptions(), NativeVisualOptions.defaults())
        assertEquals(HudOptions(), HudOptions.defaults())
        assertEquals(NativeSoundOptions(), NativeSoundOptions.defaults())
        assertThrows(IllegalArgumentException::class.java) {
            copied.copy(npcEffectsFade = Duration.ofSeconds(Long.MAX_VALUE))
        }
        val configured =
            NativePreferences.withSounds(
                NativePreferences.withNpcPanel(
                    NativePreferences.withHud(
                        NativePreferences.withVisuals(base, copied),
                        HudOptions(
                            choicePlacement = LayoutProfile.ChoicePlacement.LEFT,
                            style = LayoutProfile.Style.HUD_CARDS,
                        ),
                    ),
                    NpcPanelOptions(24.5, 30.0),
                ),
                NativeSoundOptions(typingSound = true, choiceSounds = true),
            )
        assertEquals("npc", configured.surfaceKey)
        assertEquals(Duration.ofMillis(35), configured.graphemeDelay)
        assertTrue(configured.reducedMotion)
        assertEquals("preserved", configured.effects["consumer:extension"])
        assertEquals("left", configured.effects["hudChoices"])
        assertEquals("cards", configured.effects["hudStyle"])
        assertEquals("true", configured.effects["hideHud"])
        assertEquals("250", configured.effects["npcEffectsFadeMs"])
        assertEquals("true", configured.effects["typingSound"])
        assertEquals("true", configured.effects["choiceSounds"])
        assertEquals(NpcPanelOptions(24.5, 30.0), NpcPanelOptions.from(configured))
        assertEquals(mapOf("consumer:extension" to "preserved"), base.effects)
        val origins =
            listOf(
                    HudOptions::class.java,
                    NativeVisualOptions::class.java,
                    NativeSoundOptions::class.java,
                    NativePreferences::class.java,
                    PresentationPreferences::class.java,
                    LayoutProfile::class.java,
                )
                .joinToString("") { type ->
                    val path = Path.of(type.protectionDomain.codeSource.location.toURI())
                    assertTrue(
                        path.fileName.toString().endsWith(".jar"),
                        "Expected published Maven JAR: $path",
                    )
                    val hash =
                        HexFormat.of()
                            .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                    .digest(Files.readAllBytes(path))
                            )
                    "MAVEN_ORIGIN ${type.name} ${path.toUri()}\nCONSUMER_JAR ${path.fileName} sha256=$hash\n"
                }
        val log = Path.of("build/test-origins/native-options-kotlin.log")
        Files.createDirectories(log.parent)
        Files.writeString(log, origins)
    }
}
