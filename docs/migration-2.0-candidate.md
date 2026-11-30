<a id="api-migration-for-the-20-candidate"></a>

# API migration for 2.0

This guide targets the 2.0 API. [Releases](https://github.com/groundsgg/library-dialogue/releases) lists published versions; local qualification does not establish remote publication. The historical filename is retained for stable links.

The development-major comparator records the reviewed native JVM breaks below while the strict legacy CLI remains available for 1.x and rejects those breaks. Schema pins, artifacts, frozen binaries and current Maven consumer checks stay distinct. The [release API reference instructions](../CONTRIBUTING.md#release-api-reference-selection) explain explicit trusted 2.x `--baseline` selection and review-only collection. The production trust map is currently empty; this guide does not accept or publish a new baseline.

`PresentationPreferences` now exposes four immutable Kotlin properties. Update
Kotlin source as follows:

| Previous Kotlin call          | 2.0 Kotlin property         | Retained Java/JVM call        |
| ----------------------------- | --------------------------- | ----------------------------- |
| `preferences.surfaceKey()`    | `preferences.surfaceKey`    | `preferences.surfaceKey()`    |
| `preferences.graphemeDelay()` | `preferences.graphemeDelay` | `preferences.graphemeDelay()` |
| `preferences.reducedMotion()` | `preferences.reducedMotion` | `preferences.reducedMotion()` |
| `preferences.effects()`       | `preferences.effects`       | `preferences.effects()`       |

Getter-level `@JvmName` preserves the original JVM method names and descriptors.
Java source and already compiled Kotlin consumers continue to call those methods.
Kotlin source using the old method syntax must migrate to the properties; there
are no duplicate method aliases or JavaBean getters.

Kotlin construction supports named arguments and defaults:

```kotlin
val defaults = PresentationPreferences()
val npc = PresentationPreferences(surfaceKey = "npc", reducedMotion = true)
```

The constructor defaults are `surfaceKey = "hud"`,
`graphemeDelay = Duration.ofMillis(35)`, `reducedMotion = false`, and
`effects = emptyMap()`. The existing static `PresentationPreferences.defaults()`
factory remains equivalent. Java retains the four-argument constructor and gains
a zero-argument constructor. Delay validation remains inclusive from zero to
60 seconds. Effects remain a defensive, unmodifiable `Map.copyOf` snapshot that
rejects null keys and values; equality, hashing and text representation retain
their existing value behavior.

## Minestom request properties and optional listener

`MinestomDialogueRequest` now exposes thirteen immutable Kotlin properties.
This is a 2.0 Kotlin source change. Java source and
existing JVM signatures remain compatible:

| Previous Kotlin call       | 2.0 Kotlin property      | Retained Java/JVM call     |
| -------------------------- | ------------------------ | -------------------------- |
| `request.requestId()`      | `request.requestId`      | `request.requestId()`      |
| `request.player()`         | `request.player`         | `request.player()`         |
| `request.hostGeneration()` | `request.hostGeneration` | `request.hostGeneration()` |
| `request.content()`        | `request.content`        | `request.content()`        |
| `request.services()`       | `request.services`       | `request.services()`       |
| `request.context()`        | `request.context`        | `request.context()`        |
| `request.locale()`         | `request.locale`         | `request.locale()`         |
| `request.preferences()`    | `request.preferences`    | `request.preferences()`    |
| `request.speakers()`       | `request.speakers`       | `request.speakers()`       |
| `request.actors()`         | `request.actors`         | `request.actors()`         |
| `request.controls()`       | `request.controls`       | `request.controls()`       |
| `request.openingImpulse()` | `request.openingImpulse` | `request.openingImpulse()` |
| `request.speechListener()` | `request.speechListener` | `request.speechListener()` |

Kotlin supports named arguments and may omit only `speechListener`:

```kotlin
val request = MinestomDialogueRequest(
    requestId = "guide-start",
    player = player,
    hostGeneration = generation,
    content = content,
    services = services,
    context = context,
    locale = locale,
    preferences = preferences,
    speakers = speakers,
    actors = null,
    controls = controls,
    openingImpulse = openingImpulse,
)
```

The omitted listener is the same `MinestomDialogueSpeechListener.NO_OP` singleton.
Pass `speechListener = listener` to retain an explicit listener. Every other
parameter remains required, including the nullable `actors` parameter. Request
IDs must remain nonblank; host generation and opening impulse must remain
nonnegative. Context and speaker maps remain defensive, unmodifiable
`Map.copyOf` snapshots that reject null keys and values. Equality, hash code and
text representation preserve the existing omission of `speechListener`.

Java keeps both existing constructors and all thirteen original accessor names;
no JavaBean getters or duplicate Kotlin method aliases are added:

```java
var defaults = new MinestomDialogueRequest(
    requestId, player, hostGeneration, content, services, context, locale,
    preferences, speakers, actors, controls, openingImpulse);
var explicit = new MinestomDialogueRequest(
    requestId, player, hostGeneration, content, services, context, locale,
    preferences, speakers, actors, controls, openingImpulse, listener);
assert defaults.speechListener() == MinestomDialogueSpeechListener.NO_OP;
assert explicit.speechListener() == listener;
```

The Kotlin default generates a synthetic default constructor in addition to the
two retained Java constructors. It does not change native connection ownership,
session lifecycle, input, sound, scheduling or presentation behavior.

The historical binary consumer snapshot and all API/schema baselines remain
unchanged. Native JVM constructor and SPI breaks are listed in the exact reviewed
major-candidate manifest. The supported-signature classifier, actual Dokka boundary checks and shared
implementation opt-in are delivered. These checks distinguish supported APIs
from JVM-visible shared helpers; they do not accept a new release baseline.

## Core author and runtime value properties

The final immutable values in `DialogueDefinition` (including its manually
implemented nested values), `ArgumentValue.Number`, `DialogueStart`,
`DialogueView`, `DialogueEnd`, `DialogueStartResult.Rejected` and `TypingTiming`
now expose their stored values as Kotlin properties:

| Previous Kotlin call    | 2.0 Kotlin property   | Retained Java/JVM call  |
| ----------------------- | --------------------- | ----------------------- |
| `definition.nodes()`    | `definition.nodes`    | `definition.nodes()`    |
| `message.choices()`     | `message.choices`     | `message.choices()`     |
| `number.value()`        | `number.value`        | `number.value()`        |
| `start.context()`       | `start.context`       | `start.context()`       |
| `view.renderRevision()` | `view.renderRevision` | `view.renderRevision()` |
| `end.pendingActions()`  | `end.pendingActions`  | `end.pendingActions()`  |
| `rejected.problems()`   | `rejected.problems`   | `rejected.problems()`   |
| `timing.enteredNanos()` | `timing.enteredNanos` | `timing.enteredNanos()` |

This is an intentional Kotlin source change for 2.0. Getter-level
`@JvmName` retains each Java/JVM accessor name and descriptor. Constructor argument
names, order, nullability and validation stay the same; no defaults or aliases
are added. Kotlin metadata intentionally changes from functions to properties.
Callers using Kotlin reflection or callable references should recompile and adapt
function references to property references or property getters as appropriate.
The retained descriptors preserve Java source calls and direct calls from
already compiled clients; this does not promise unchanged reflective Kotlin
behavior. Current Java and Kotlin fixture consumers exercise those direct public
JAR calls and the new Kotlin property syntax. Existing scalar records already expose Kotlin properties and retain
their record behavior. Runtime/SPI queries and lifecycle operations remain
functions, including `handle.snapshot()`, `handle.completion()` and
`timing.remainingNanos(now)`.

Collections remain defensive, unmodifiable snapshots. Definition nodes retain
insertion order; scalar arguments retain their existing copying and decimal
normalization. Equality, hash codes and text representations are unchanged.
For example, Kotlin can safely retain `start.context` after the caller changes
the input map. Java continues to use `start.context()` for that same snapshot.
No data-class `copy` method or mutable collection view is introduced. Typing
clock timestamps and delays remain nanoseconds in the injected scheduler clock;
absolute timestamps can be negative or wrapped.

## Native connection scope and input source

Replace `gg.grounds.dialogue.minestom.internal.ConnectionGuard` with supported
`gg.grounds.dialogue.minestom.MinestomConnectionScope`. Replace
`internal.DialogueInputSource` imports with
`gg.grounds.dialogue.minestom.input.DialogueInputSource`; the renderer implements
this public SPI. No compatibility aliases are provided. Recompile custom native
pipelines against 2.0: old native constructor descriptors, renderer
superinterface and catcher static/companion signatures intentionally change.
Compiler-emitted constructor/test-seam forms are included in the reviewed JVM
break inventory; Kotlin-internal seams remain unsupported for application use.

Create one scope, fresh registry and renderer per session, even for the same
player/generation/instance. Share their exact references across native components:

```kotlin
val scope = MinestomConnectionScope(player, generation, player.instance)
val targets = SurfaceInputTargets()
val tokens = ChatInputTokens(scope, targets, clock::nanoTime)
val chat = ChatDialogueSurface(scope, targets, tokens, sink, labels, controls, "/dialogue_input")
val renderer = MinestomDialogueRenderer(
    scope, mapOf("chat" to DialoguePresenter.SurfaceProfile.semantic(chat)),
    clock, controls, labels, targets, status, tokens, { null },
)
val input: DialogueInputSource = renderer
```

Java uses the same argument order:

```java
var scope = new MinestomConnectionScope(player, generation, player.getInstance());
var targets = new SurfaceInputTargets();
var tokens = new ChatInputTokens(scope, targets, clock::nanoTime);
var chat = new ChatDialogueSurface(scope, targets, tokens, sink, labels, controls, "/dialogue_input");
var renderer = new MinestomDialogueRenderer(scope,
    Map.of("chat", DialoguePresenter.SurfaceProfile.semantic(chat)),
    clock, controls, labels, targets, status, tokens, () -> null);
DialogueInputSource input = renderer;
```

The renderer's seven-argument overload omits tokens and geometry. It and the full
constructor with null tokens still render output; their own `resolveChat` returns
empty. Resolve externally through the exact chat issuer store in that case.
An explicit store must be the identical object used by every directly known chat
surface, even if another store has the same scope and registry. Profile maps are
copied and directly known native surfaces under every key are checked. Custom
wrappers, sink/speaker/geometry callbacks and input `Target` wiring remain the
application's responsibility.

HUD now takes `(scope, packs, assets, channels, targets, clock, diagnostic)`;
NPC appends `speaker` before `diagnostic`. Input adapter constructors take
`(scope, profile, clock, cancellation, target, occlusion)` and optionally append
`RuntimeOptions.Budgets`; the short overload retains its existing budgets.
Catcher acquisition becomes `PrivateInteractionCatcher.open(scope)` in Java,
or `PrivateInteractionCatcher.Companion.open(scope)` in Kotlin. Spawn targets the
scope's owning instance. There is no separate player or generation parameter.

Renderer requests and direct surface contexts must use the player's UUID string
and the scope's host generation. `SurfaceContext.generation` independently retires
surface output and may differ. Every frame must identify its prepared/open
session. Invalid ownership fails the asynchronous operation before fallback,
callbacks, targets or acquisitions change; valid prior output stays usable.
A borrowed NPC binding must use the exact owning instance before its snapshot is
read. Foreign bindings cannot become follow or close callback sources.

`isCurrent()` requires validity, online state and exact instance. `matches()` also
requires player reference and generation. `hasCurrentConnection()` intentionally
ignores invalidation so accepted terminal sound and guarded restoration can run.
Invalidation is idempotent and generation is nonnegative. It fences work rather
than proving Core stopped or cleanup completed. Native cancellation invalidates
before its own stop work; ticket cancellation signals Core first. Direct Core
stops follow Core, and native completion observers run after Core completion.
Exceptional completion/deadline expiry can leave owned late resources: retain the
scope and keep the scheduler alive until final asynchronous cleanup settles.
Token resolution retains separate player/generation/online, expiry and current
semantic-target checks, including same-section rebasing with the original expiry.

The external Maven fixture contains complete [Java](../fixtures/minestom-consumer/src/test/java/example/NativePipeline.java)
and [Kotlin](../fixtures/minestom-consumer/src/test/kotlin/example/NativePipelineConsumerTest.kt)
custom pipelines. Both run real output ACK, native targets, chat capability input
through Core, owner rejection, retirement and owned entity cleanup using published
JARs and a public scheduler implementation.

### Proven frame rejection

`DialogueSurface.FrameRejected(message)` is an additive Presentation SPI marker
for a failed `SurfaceHandle.replace` that committed no owned output, input or
resource mutation. Native foreign-session and foreign-instance binding checks
use it. The presenter and native renderer keep the last physically acknowledged
view/page and reject observers associated with the offending attempted write;
newer queued work keeps its existing absolute deadline. A first rejected frame
may be retried before the original request deadline. Duplicate/lower-revision
observers associated with the rejected attempt cannot become successful by
acknowledging restored old output. Unattempted coalesced/stale views retain the
existing acknowledgement contract and are not individually preflighted.

The marker is recognized through `CompletionException`/`ExecutionException`
wrappers only. An ordinary failure with this marker somewhere in its cause chain
is still ordinary. Custom surfaces must make the no-mutation guarantee before
emitting it; partial writes, unknown errors, failed acquisitions, genuine lost
anchors and timeouts do not qualify. Those failures retain existing failure and
cleanup handling. Core remains free to stop when its own render operation fails.

Browse cursor changes commit on frame ACK. A rejected browse retains the matching
visible page and targets; validated native writes still retire old inputs before
publishing their new acknowledged targets. The existing adapter impulse and
surface-retirement fences remain in place. Refresh after rejection uses the last
physical ACK rather than replaying the rejected desired view.

A nested surface's `FrameRejected` certifies only that nested operation. Built-in
native surfaces preserve the marker only for their own proven early validation;
a sink, output/effect lease, release or acquisition failure cannot certify the
enclosing frame. After owned work may have begun, nested markers become ordinary
failures with their cause retained, and normal fatal/cleanup handling applies.

Browse observers also carry page-intent identity. An immediate duplicate shares
the current pending intent; returning to an offset after an intervening intent
creates a new one. Rejecting offset 3 keeps a newer queued offset 6 eligible for
its own write/ACK. Native page staging happens immediately before that selected
write in the existing serial queue. Unattempted pages on the same acknowledged
semantic view may coalesce and share the selected attempt's `ACCEPTED`/`STALE`
outcome; this does not promise that every superseded page was drawn. `ACCEPTED`
requires its selected actual frame ACK, while a selected invalid page is `STALE`
after that ACK. Already-stale target/view admission is still denied, and queued
work keeps the existing absolute deadline. A failed intent cannot be applied
later by an unrelated refresh.

## Locale completion and malformed stamped input

Await `refreshLocale` when a caller needs confirmation of the explicit corrected publication. Its snapshot can show the accepted locale before completion. `UPDATED` now waits for that operation's bounded renderer acknowledgement; same-locale progression and renderer coalescing remain valid. Superseded/outdated requests return `STALE`, a winning stop returns `ENDED`, and current replacement errors remain exceptional. Native tickets preserve these typed outcomes, including nonfatal stale updates after startup. Locale-only startup waits for corrected output even without a following preference update.

Select/Confirm constructors keep nullable stamps and choice IDs. An active session now rejects a missing stamp nonfatally as `INVALID` without consuming an impulse or changing the view. Queue admission can return `BUSY` first, and inactive owners return `ENDED`. Continue/reveal with a valid stamp and null choice ID is unchanged. No schema or public signature migration is required for these semantic corrections.

## Host, catalogue and context values

Stored values in `HostCatalog`, `ProviderSpec`, `ValidatedDialogue`,
`ValidationReport`, `LocaleContext`, `TextCatalog`, `HostBindings`, and the final
actor, condition, action and text request payloads now use Kotlin properties.
For example, migrate `report.validated()` to `report.validated`,
`locale.tag()` to `locale.tag`, and `request.arguments()` to `request.arguments`.
Java retains the original accessor names and descriptors through getter-level
`@JvmName`; Kotlin source and callable references require the property form.
The existing Kotlin metadata/reflection source-major caveat applies.

Collection snapshots, locale normalization and host-owned provider references
retain their existing behavior. `LocaleContext.tag` and `fallbackTag` are
normalized context tags and do not guarantee catalogue support. Host condition,
action and speaker IDs and text catalogue keys remain distinct from resolved
view text. The stored `ValidatedDialogue.contentPin` is a property;
`TextCatalog.contentPin()`, `structuralProblems(...)` and
`ValidationReport.isValid()` remain computations. All port, provider, resolver,
lifecycle and builder operations remain methods.

## Adapter and output values

Final stored values in presentation layouts, themes, label payloads, widget frames,
JSON results and prepared context, native service/input/speech/output payloads,
verified asset metadata, and Testkit recording snapshots now use Kotlin properties.
For example, use `decoded.validated`, `layout.lines`, `frame.widgets`,
`profile.confirm`, and `recording.frames`. Java retains the original accessor
names and descriptors through getter-level `@JvmName`. Kotlin source, callable
references and metadata/reflection consumers must adopt the property form.

Collection snapshots, copied trigger sets, constructor defaults, validation and
record types retain their existing behavior. Speaker bindings and service payloads
retain borrowed host references. Recorded snapshots remain fixed while
`current()` and `snapshots()` continue to observe live owners. Layout, resolving,
loading, activation, rendering, listener and lifecycle operations remain methods.
Derived queries such as `isValid()`, `enabled()`, `canvasBounds()`, `themeId()` and
`hitRect()` remain methods. `ContentSources.dialogues()/texts()/hostCatalog()` and
`AssetBundle.manifestBytes()/entries()` remain explicit copying operations.
