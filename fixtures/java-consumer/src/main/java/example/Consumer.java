package example;

import gg.grounds.dialogue.core.port.*;
import gg.grounds.dialogue.core.runtime.*;
import gg.grounds.dialogue.core.text.*;
import gg.grounds.dialogue.json.*;
import gg.grounds.dialogue.presentation.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

public final class Consumer {
  static byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  static <T> T done(CompletionStage<T> s) {
    if (!s.toCompletableFuture().isDone())
      throw new IllegalStateException("Consumer unexpectedly waits");
    return s.toCompletableFuture().join();
  }

  public static void main(String[] args) {
    var defaults = PresentationPreferences.defaults();
    var explicit = new PresentationPreferences("hud", Duration.ofMillis(35), false, Map.of());
    if (!defaults.equals(explicit)
        || !defaults.equals(new PresentationPreferences())
        || !defaults.surfaceKey().equals("hud")
        || !defaults.graphemeDelay().equals(Duration.ofMillis(35))
        || defaults.reducedMotion()
        || !defaults.effects().isEmpty())
      throw new AssertionError("Java preference constructors and accessors changed");
    for (Map<String, String> invalid :
        List.of(
            Collections.<String, String>singletonMap(null, "value"),
            Collections.<String, String>singletonMap("key", null))) {
      try {
        new PresentationPreferences("hud", Duration.ZERO, false, invalid);
        throw new AssertionError("Null effect entry accepted");
      } catch (NullPointerException expected) {
        // Map.copyOf must continue to reject null keys and values from Java.
      }
    }
    String definition =
        """
        {"schemaVersion":1,"id":"consumer:hello","contentVersion":"1","entry":"hello","locales":{"default":"en","supported":["en"]},"nodes":{"hello":{"type":"message","speaker":"npc","text":"line","next":"end"},"end":{"type":"end","reason":"completed"}}}
        """;
    String host =
        """
        {"schemaVersion":1,"generation":"public","speakers":["npc"],"conditions":{},"actions":{},"gestures":[],"capabilities":[],"durableOutcomes":false}
        """;
    var decoded =
        new DialogueJsonCodec()
            .decode(
                bytes(definition),
                Map.of("en", bytes("{\"line\":\"Hello external consumer\"}")),
                bytes(host));
    if (!decoded.isValid()) throw new AssertionError(decoded.problems());
    var content = decoded.validated();
    var localeContext = new LocaleContext("EN-us", 7, "DE-de");
    var textRequest = new TextResolver.TextRequest("line", Map.of(), localeContext);
    if (!localeContext.tag().equals("en-US")
        || !localeContext.fallbackTag().equals("de-DE")
        || localeContext.revision() != 7
        || !textRequest.key().equals("line")
        || !textRequest.arguments().isEmpty()
        || textRequest.locale() != localeContext
        || !content.catalog().generation().equals("public")
        || content.texts().locales().isEmpty()
        || content.limits() == null
        || content.contentPin() != content.contentPin())
      throw new AssertionError("Host/localeContext Java accessors changed");
    var valueGraphemes = new ArrayList<>(List.of("A", "B"));
    var valueAdvances = new ArrayList<>(List.of(4.0, 5.0));
    var valueLine = new TextLayout.Line(2, valueGraphemes, valueAdvances, 9.0);
    var valueLines = new ArrayList<>(List.of(valueLine));
    var valueLayout = new TextLayout.TextLayoutResult(valueLines, 9.0, 16.0, null);
    valueGraphemes.clear();
    valueAdvances.clear();
    valueLines.clear();
    if (!valueLayout.visible(3).equals(List.of("A"))
        || !valueLayout.lines().getFirst().advances().equals(List.of(4.0, 5.0))
        || valueLine.startGrapheme() != 2
        || valueLine.width() != 9.0
        || valueLayout.height() != 16.0
        || valueLayout.problem() != null)
      throw new AssertionError("Output value Java constructors or snapshot accessors changed");
    var author = content.definition();
    if (!author.id().equals("consumer:hello")
        || !author.entry().equals("hello")
        || !new ArrayList<>(author.nodes().keySet()).equals(List.of("hello", "end")))
      throw new AssertionError("Author properties lost their Java accessors or node order");
    var required = new java.util.HashSet<>(Set.of("camera"));
    var capabilities =
        new gg.grounds.dialogue.core.definition.DialogueDefinition.Capabilities(required, Set.of());
    required.clear();
    if (!capabilities.required().equals(Set.of("camera")))
      throw new AssertionError("Capability snapshot changed");
    try {
      capabilities.required().clear();
      throw new AssertionError("Capability snapshot is mutable");
    } catch (UnsupportedOperationException expected) {
      // The Java accessor returns the defensive immutable snapshot.
    }
    var number =
        new gg.grounds.dialogue.core.definition.ArgumentValue.Number(
            new java.math.BigDecimal("12.300"));
    if (!number.value().equals(new java.math.BigDecimal("12.3")))
      throw new AssertionError("Number normalization changed");
    var clock =
        new DialogueScheduler() {
          public void execute(Runnable r) {
            r.run();
          }

          public ScheduledTask schedule(Duration d, Runnable r) {
            return () -> {};
          }

          public long nanoTime() {
            return 0;
          }
        };
    var frames = new ArrayList<WidgetFrame>();
    int[] closes = {0};
    DialogueSurface surface =
        context ->
            CompletableFuture.completedFuture(
                new DialogueSurface.SurfaceHandle() {
                  public CompletionStage<Void> replace(WidgetFrame frame) {
                    frames.add(frame);
                    return CompletableFuture.completedFuture(null);
                  }

                  public CompletionStage<Void> closeAsync() {
                    closes[0]++;
                    return CompletableFuture.completedFuture(null);
                  }
                });
    var presenter =
        new DialoguePresenter(
            Map.of("chat", DialoguePresenter.SurfaceProfile.semantic(surface)), clock);
    var bindings =
        new HostBindings(
            "public",
            Map.of(),
            Map.of(),
            null,
            TextResolver.catalogue(content.texts(), "en"),
            presenter,
            null,
            Set.of());
    var runtime = DialogueRuntime.create(RuntimeOptions.defaults(clock));
    var result =
        done(
            runtime.start(
                new DialogueStart(
                    "java-consumer",
                    "external",
                    1,
                    content,
                    bindings,
                    Map.of(),
                    new LocaleContext("en", 0, "en"),
                    new PresentationPreferences("chat", Duration.ZERO, true, Map.of()),
                    new CancellationToken(),
                    0)));
    var h = ((DialogueStartResult.Started) result).handle();
    if (!h.snapshot().text().equals("Hello external consumer") || frames.isEmpty())
      throw new AssertionError("Actual runtime did not render");
    var v = h.snapshot();
    done(
        h.submit(
            new DialogueInput.Confirm(
                new DialogueInput.InputStamp(v.sessionId(), v.renderRevision(), 1), null)));
    if (done(h.completion()).reason() != DialogueEndReason.COMPLETED || closes[0] != 1)
      throw new AssertionError("Owned close failed");
    done(runtime.closeAsync());
    for (Class<?> type :
        List.of(DialogueRuntime.class, DialogueJsonCodec.class, DialoguePresenter.class)) {
      var url = type.getProtectionDomain().getCodeSource().getLocation();
      if (!url.getPath().endsWith(".jar"))
        throw new AssertionError("Composite/class-directory origin: " + url);
      System.out.println("MAVEN_ORIGIN " + type.getName() + " " + url);
    }
    System.out.println("CONSUMER_OK java");
  }
}
