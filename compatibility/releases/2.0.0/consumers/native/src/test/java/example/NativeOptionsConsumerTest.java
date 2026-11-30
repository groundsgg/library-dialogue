package example;

import static org.junit.jupiter.api.Assertions.*;

import gg.grounds.dialogue.core.runtime.PresentationPreferences;
import gg.grounds.dialogue.minestom.HudOptions;
import gg.grounds.dialogue.minestom.NativePreferences;
import gg.grounds.dialogue.minestom.NativeSoundOptions;
import gg.grounds.dialogue.minestom.NativeVisualOptions;
import gg.grounds.dialogue.minestom.NpcPanelOptions;
import gg.grounds.dialogue.presentation.LayoutProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NativeOptionsConsumerTest {
  @Test
  void javaCanonicalRecordsCopyFactoriesAndStaticMappersLinkAgainstPublishedJars() throws Exception {
    var base = new PresentationPreferences(
        "npc", Duration.ofMillis(35), true, Map.of("consumer:extension", "preserved"));
    var visual = new NativeVisualOptions(0.35, false, true, true, Duration.ofMillis(250));
    var copy = visual.copy(
        visual.npcVerticalOffsetBlocks(), true, visual.vignette(), visual.npcBackdrop(),
        visual.npcEffectsFade());
    assertFalse(visual.hideHud());
    assertTrue(copy.hideHud());
    assertEquals(Duration.ofMillis(250), copy.npcEffectsFade());
    assertEquals(NativeVisualOptions.defaults(), new NativeVisualOptions(0.0, false, false, false, Duration.ZERO));
    assertEquals(HudOptions.defaults(), new HudOptions(LayoutProfile.ChoicePlacement.BELOW, LayoutProfile.Style.HUD));
    assertEquals(NativeSoundOptions.defaults(), new NativeSoundOptions(false, false));
    assertThrows(IllegalArgumentException.class,
        () -> visual.copy(0.35, false, true, true, Duration.ofNanos(1)));
    assertThrows(NullPointerException.class,
        () -> new NativeVisualOptions(0.35, false, true, true, null));
    assertThrows(NullPointerException.class, () -> NativePreferences.withVisuals(null, visual));
    assertThrows(NullPointerException.class, () -> NativePreferences.withVisuals(base, null));

    var configured = NativePreferences.withSounds(
        NativePreferences.withNpcPanel(
            NativePreferences.withHud(
                NativePreferences.withVisuals(base, copy),
                new HudOptions(LayoutProfile.ChoicePlacement.RIGHT, LayoutProfile.Style.HUD_SPLIT)),
            new NpcPanelOptions(24.5, 30.0)),
        new NativeSoundOptions(true, true));
    assertEquals("npc", configured.surfaceKey());
    assertEquals(Duration.ofMillis(35), configured.graphemeDelay());
    assertTrue(configured.reducedMotion());
    assertEquals("preserved", configured.effects().get("consumer:extension"));
    assertEquals("right", configured.effects().get("hudChoices"));
    assertEquals("split", configured.effects().get("hudStyle"));
    assertEquals("true", configured.effects().get("hideHud"));
    assertEquals("250", configured.effects().get("npcEffectsFadeMs"));
    assertEquals("true", configured.effects().get("typingSound"));
    assertEquals("true", configured.effects().get("choiceSounds"));
    assertEquals(new NpcPanelOptions(24.5, 30.0), NpcPanelOptions.from(configured));
    assertEquals(Map.of("consumer:extension", "preserved"), base.effects());
    assertThrows(UnsupportedOperationException.class, () -> configured.effects().clear());

    var origins = new StringBuilder();
    for (var type : new Class<?>[] {
        HudOptions.class, NativeVisualOptions.class, NativeSoundOptions.class, NativePreferences.class,
        PresentationPreferences.class, LayoutProfile.class}) {
      var path = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
      assertTrue(path.getFileName().toString().endsWith(".jar"), "Expected published Maven JAR: " + path);
      var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
      origins.append("MAVEN_ORIGIN ").append(type.getName()).append(" ").append(path.toUri()).append('\n');
      origins.append("CONSUMER_JAR ").append(path.getFileName()).append(" sha256=").append(hash).append('\n');
    }
    var log = Path.of("build/test-origins/native-options-java.log");
    Files.createDirectories(log.getParent());
    Files.writeString(log, origins);
  }
}
