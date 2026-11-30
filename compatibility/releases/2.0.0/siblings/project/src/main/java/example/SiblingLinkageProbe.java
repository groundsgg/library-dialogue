package example;

import static org.junit.jupiter.api.Assertions.*;

import gg.grounds.dialogue.core.port.DialogueRenderer;
import gg.grounds.dialogue.core.port.DialogueScheduler;
import gg.grounds.dialogue.core.runtime.CancellationToken;
import gg.grounds.dialogue.core.runtime.DialogueView;
import gg.grounds.dialogue.core.runtime.PresentationPreferences;
import gg.grounds.dialogue.core.runtime.RuntimeOptions;
import gg.grounds.dialogue.core.validation.ContentPin;
import gg.grounds.dialogue.presentation.DialoguePresenter;
import gg.grounds.dialogue.presentation.DialogueSurface;
import gg.grounds.dialogue.presentation.WidgetFrame;
import java.io.PrintWriter;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import net.minestom.testing.Env;
import net.minestom.testing.EnvTest;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

/**
 * Compiled once against the pinned pre-boundary sibling JARs. Candidate runs reuse these exact
 * classes and call the actual old Presenter and native renderer/adapter.
 */
public final class SiblingLinkageProbe {
  public static final class Agent {
    static Instrumentation instrumentation;

    public static void premain(String arguments, Instrumentation value) {
      instrumentation = value;
    }
  }

  public static final class Clock implements DialogueScheduler {
    private long now;
    private long sequence;
    private final PriorityQueue<Scheduled> tasks =
        new PriorityQueue<>(Comparator.comparingLong((Scheduled task) -> task.when)
            .thenComparingLong(task -> task.sequence));

    private static final class Scheduled {
      final long when;
      final long sequence;
      final Runnable command;
      boolean cancelled;

      Scheduled(long when, long sequence, Runnable command) {
        this.when = when;
        this.sequence = sequence;
        this.command = command;
      }
    }

    public void execute(Runnable command) {
      command.run();
    }

    public ScheduledTask schedule(Duration delay, Runnable command) {
      var task = new Scheduled(now + delay.toNanos(), sequence++, command);
      tasks.add(task);
      return () -> task.cancelled = true;
    }

    public long nanoTime() {
      return now;
    }

    void advanceTo(long target) {
      if (target < now) throw new AssertionError("Clock moved backwards");
      int iterations = 0;
      while (!tasks.isEmpty() && tasks.peek().when <= target) {
        if (++iterations > 10000) throw new AssertionError("Unbounded scheduled work");
        var task = tasks.remove();
        now = task.when;
        if (!task.cancelled) execute(task.command);
      }
      now = target;
    }
  }

  private static final UUID SESSION = UUID.fromString("40000000-0000-0000-0000-000000000001");

  private static RuntimeOptions.Budgets budgets() {
    return new RuntimeOptions.Budgets(
        Duration.ofNanos(50), Duration.ofNanos(50), Duration.ofNanos(50), Duration.ofNanos(50));
  }

  private static DialogueRenderer.PresentationRequest request(long deadline) {
    return new DialogueRenderer.PresentationRequest(
        SESSION, "player", 1,
        new PresentationPreferences("semantic", Duration.ZERO, false, Map.of()),
        new CancellationToken(), deadline, budgets());
  }

  private static DialogueView view(long revision) {
    return new DialogueView(
        SESSION, new ContentPin("0".repeat(64)), "start", 1,
        DialogueView.State.WAITING_FOR_INPUT, revision, 1, "en", "Guide", "Choose",
        List.of(new DialogueView.ChoiceView("answer", "Continue", DialogueView.Availability.AVAILABLE, "")),
        "answer", 6, 6, DialogueView.HintPhase.CHOOSE, "", null);
  }

  private static final class Surface implements DialogueSurface {
    final List<Long> frames = new ArrayList<>();
    int closes;
    CompletableFuture<SurfaceHandle> opening;
    CompletableFuture<Void> closing = CompletableFuture.completedFuture(null);
    CompletableFuture<Void> firstAck;
    Runnable firstWrite;

    final SurfaceHandle handle = new SurfaceHandle() {
      public CompletionStage<Void> replace(WidgetFrame frame) {
        frames.add(frame.semantic().stateRevision());
        if (frames.size() == 1) {
          if (firstWrite != null) firstWrite.run();
          if (firstAck != null) return firstAck;
        }
        return CompletableFuture.completedFuture(null);
      }

      public CompletionStage<Void> closeAsync() {
        closes++;
        return closing;
      }
    };

    public CompletionStage<SurfaceHandle> open(SurfaceContext context) {
      return opening != null ? opening : CompletableFuture.completedFuture(handle);
    }
  }

  private static DialoguePresenter presenter(Surface surface, Clock clock) {
    return new DialoguePresenter(Map.of("semantic", DialoguePresenter.SurfaceProfile.semantic(surface)), clock);
  }

  private static void presenterNestedQueueAndAcknowledgements() {
    var clock = new Clock();
    var surface = new Surface();
    surface.firstAck = new CompletableFuture<>();
    var handle = presenter(surface, clock).prepare(request(1000)).toCompletableFuture().join();
    var nested = new AtomicReference<CompletionStage<Void>>();
    surface.firstWrite = () -> nested.set(handle.replace(view(2)));
    var first = handle.replace(view(1)).toCompletableFuture();
    assertEquals(List.of(1L), surface.frames, "Nested write must wait behind the admitted ACK");
    assertFalse(first.isDone());
    assertNotNull(nested.get());
    assertFalse(nested.get().toCompletableFuture().isDone());
    surface.firstAck.complete(null);
    first.join();
    nested.get().toCompletableFuture().join();
    assertEquals(List.of(1L, 2L), surface.frames, "Old Presenter must retain serialized command order");
    handle.closeAsync().toCompletableFuture().join();
    assertEquals(1, surface.closes);
    assertTrue(handle.replace(view(3)).toCompletableFuture().isCompletedExceptionally());
    assertEquals(List.of(1L, 2L), surface.frames, "Closed owner cannot mutate output");
    System.out.println("OLD_PRESENTER_QUEUE_ACK_OK writes=2 nestedOrder=true postCloseWrites=0");
  }

  private static void presenterBoundedWaitAndLateAcquisition() {
    var clock = new Clock();
    var surface = new Surface();
    surface.opening = new CompletableFuture<>();
    var prepared = presenter(surface, clock).prepare(request(100)).toCompletableFuture();
    assertFalse(prepared.isDone());
    clock.advanceTo(151);
    assertTrue(prepared.isCompletedExceptionally(), "Preparation and uncertain cleanup must be bounded");
    assertEquals(0, surface.closes);
    surface.opening.complete(surface.handle);
    clock.advanceTo(1000);
    assertEquals(1, surface.closes, "Late handle must be disposed exactly once");
    assertTrue(prepared.isCompletedExceptionally(), "Late acquisition cannot reopen admission");
    assertTrue(surface.frames.isEmpty());
    System.out.println("OLD_PRESENTER_LATE_ACQUISITION_OK bounded=true closes=1 lateWrites=0");
  }

  private static void presenterCleanupRemainsFenced(boolean uncertain) {
    var clock = new Clock();
    var surface = new Surface();
    surface.closing = uncertain ? new CompletableFuture<>()
        : CompletableFuture.failedFuture(new IllegalStateException("expected cleanup failure"));
    var handle = presenter(surface, clock).prepare(request(1000)).toCompletableFuture().join();
    handle.replace(view(1)).toCompletableFuture().join();
    var closed = handle.closeAsync().toCompletableFuture();
    clock.advanceTo(51);
    assertTrue(closed.isCompletedExceptionally(), "Failed/uncertain cleanup cannot report success");
    assertTrue(handle.replace(view(2)).toCompletableFuture().isCompletedExceptionally());
    assertEquals(List.of(1L), surface.frames);
    if (uncertain) surface.closing.complete(null);
    clock.advanceTo(1000);
    assertTrue(closed.isCompletedExceptionally(), "Late cleanup must not erase the fenced failure");
    assertTrue(handle.closeAsync().toCompletableFuture().isCompletedExceptionally());
    assertEquals(1, surface.closes);
    System.out.println("OLD_PRESENTER_CLEANUP_FENCE_OK uncertain=" + uncertain + " closes=1 postCloseWrites=0");
  }

  @EnvTest
  public static final class NativeCase {
    @Test
    void olderNativeRendererAdapterAcknowledgesHandoffAndRetiresTargets(Env env) {
      SiblingNativePipeline.exercise(env, SiblingNativePipeline::javaWiring);
    }
  }

  private static String sha256(Path path) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
  }

  private static void verifyAllRuntimeSdkOrigins(String[] args) throws Exception {
    assertNotNull(Agent.instrumentation, "The frozen probe must run with its own instrumentation agent");
    var expected = new HashMap<String, Path>();
    var digests = new HashMap<String, String>();
    for (int index = 0; index < 3; index++) {
      String module = List.of("core", "presentation", "minestom").get(index);
      Path path = Path.of(args[index * 2]).toRealPath();
      assertEquals(args[index * 2 + 1], sha256(path));
      expected.put(module, path);
      digests.put(module, args[index * 2 + 1]);
    }
    var lines = new TreeSet<String>();
    var modules = new HashSet<String>();
    for (Class<?> raw : Agent.instrumentation.getAllLoadedClasses()) {
      Class<?> type = raw;
      while (type.isArray()) type = type.componentType();
      if (!type.getName().startsWith("gg.grounds.dialogue.")) continue;
      String module = Arrays.stream(new String[] {"core", "presentation", "minestom"})
          .filter(name -> typeNameMatches(typeName(raw), name)).findFirst().orElseThrow();
      Path origin = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
      assertTrue(Files.isRegularFile(origin), "SDK project outputs are forbidden: " + origin);
      assertEquals(expected.get(module), origin, type.getName());
      assertEquals(digests.get(module), sha256(origin), type.getName());
      modules.add(module);
      lines.add(type.getName() + "\t" + module + "\t" + origin + "\t" + digests.get(module));
    }
    assertEquals(Set.of("core", "presentation", "minestom"), modules);
    Path report = Path.of(System.getProperty("dialogue.sibling.originReport"));
    Files.write(report, lines);
    System.out.println("RUNTIME_SDK_ORIGINS_OK classes=" + lines.size() + " modules=3 everyLoadedClassVerified=true");
  }

  private static String typeName(Class<?> type) {
    while (type.isArray()) type = type.componentType();
    return type.getName();
  }

  private static boolean typeNameMatches(String name, String module) {
    return name.startsWith("gg.grounds.dialogue." + module + ".");
  }

  public static void main(String[] args) throws Exception {
    assertEquals(6, args.length);
    presenterNestedQueueAndAcknowledgements();
    presenterBoundedWaitAndLateAcquisition();
    presenterCleanupRemainsFenced(false);
    presenterCleanupRemainsFenced(true);
    var listener = new SummaryGeneratingListener();
    var launcher = LauncherFactory.create();
    launcher.registerTestExecutionListeners(listener);
    launcher.execute(LauncherDiscoveryRequestBuilder.request()
        .selectors(DiscoverySelectors.selectClass(NativeCase.class)).build());
    listener.getSummary().printTo(new PrintWriter(System.out, true));
    listener.getSummary().printFailuresTo(new PrintWriter(System.out, true));
    assertEquals(1, listener.getSummary().getTestsSucceededCount(), "Real native handoff test must execute");
    assertEquals(0, listener.getSummary().getTotalFailureCount());
    System.out.println("OLD_NATIVE_PIPELINE_HANDOFF_OK realRenderer=true realAdapter=true targetRetired=true");
    verifyAllRuntimeSdkOrigins(args);
    System.out.println("FROZEN_SIBLING_PROBE_OK");
  }
}
