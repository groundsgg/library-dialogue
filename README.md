# Grounds Dialogue

Kotlin dialogue graphs, live language changes and shared HUD, NPC-panel and chat presentation for Kotlin and Java applications. This documentation targets **2.0**; published versions are listed in [Releases](https://github.com/groundsgg/library-dialogue/releases). Local qualification does not establish remote publication. See [release history](CHANGELOG.md) and [2.0 migration](docs/migration-2.0-candidate.md).

The headless SDK needs JDK 25 and no Grounds services, Scene, NPC engine, database or client extension. The optional Minestom adapter uses an application-supplied, explicitly matched server runtime. Library production code is Kotlin; Java consumers are supported by independent Maven fixtures.

## Install

After publication, all six public SDK modules are available anonymously from the fixed Maven repository below; no credentials or alternate repository are needed. The [public site](https://groundsgg.github.io/library-dialogue/) and [Releases](https://github.com/groundsgg/library-dialogue/releases) identify the release to use. The example targets `2.0.0`; confirm that version is published before resolving it.

```kotlin
repositories {
    mavenCentral()
    exclusiveContent {
        forRepository {
            maven { url = uri("https://groundsgg.github.io/library-dialogue/maven/") }
        }
        filter {
            listOf("core", "json", "presentation", "minestom", "testkit", "cli")
                .forEach { includeModule("gg.grounds", "dialogue-$it") }
        }
    }
}

dependencies {
    implementation("gg.grounds:dialogue-core:2.0.0")
}
```

<a id="planned-anonymous-retained-releases"></a>

Select modules below and use the matching source checkout for examples. The [source quickstart](docs/quickstart.md#run-from-source-without-credentials) publishes a separate local review snapshot without Grounds or GitHub credentials. Its success does not prove anonymous remote availability; the [anonymous release gate](CONTRIBUTING.md#planned-pages-publication) verifies the actual retained Maven publications and CLI ZIP. Private Lobby/NPC dependencies and the optional Grounds fork runtime have separate access requirements; they are not needed by the six public SDK modules.

## Minimal Kotlin authoring

```kotlin
import gg.grounds.dialogue.core.definition.DialogueBuilder
import gg.grounds.dialogue.core.definition.DialogueDefinition
import gg.grounds.dialogue.core.text.TextCatalog
import gg.grounds.dialogue.core.validation.HostCatalog
import gg.grounds.dialogue.core.validation.DialogueValidator
import gg.grounds.dialogue.core.validation.ValidationLimits

val definition = DialogueBuilder.dialogue("demo:hello")
    .node("start", DialogueDefinition.Message("guide", "hello", null, emptyList(), "end"))
    .node("end", DialogueDefinition.End("completed"))
    .build()
val texts = TextCatalog(mapOf("en" to mapOf("hello" to "Welcome!")))
val host = HostCatalog("v1", setOf("guide"), emptyMap(), emptyMap(), emptySet(), emptySet(), false)
val report = DialogueValidator().validate(definition, texts, host, ValidationLimits.defaults())
val content = requireNotNull(report.validated) { report.problems.toString() }
```

Only validation produces executable `ValidatedDialogue`. For a running session and Java usage, follow the [quickstart](docs/quickstart.md). Immutable authoring, runtime, host/context and adapter values use Kotlin properties; Java retains the original accessor names. Follow the [2.0 migration](docs/migration-2.0-candidate.md) for the complete source changes, the [API and ownership map](docs/architecture.md#api-and-ownership-map) for module responsibilities, and the source KDoc for [runtime ownership](dialogue-core/src/main/kotlin/gg/grounds/dialogue/core/port/DialogueRenderer.kt) and [native connection scope](dialogue-minestom/src/main/kotlin/gg/grounds/dialogue/minestom/MinestomConnectionScope.kt).

## Choose modules

All six artifacts use group `gg.grounds` and share one version.

| Artifact                | Use it for                                                | Dependencies                                                 |
| ----------------------- | --------------------------------------------------------- | ------------------------------------------------------------ |
| `dialogue-core`         | Definitions, validation, sessions, host ports             | JDK 25, Kotlin standard library                              |
| `dialogue-json`         | JSON authoring, schemas, catalogue reload                 | Core, internal Gson                                          |
| `dialogue-presentation` | Layout, themes, widgets, owned surfaces                   | Core                                                         |
| `dialogue-minestom`     | Local connection host, HUD/NPC/chat, input and pack state | Core, Presentation, internal Gson; explicit Minestom runtime |
| `dialogue-testkit`      | Virtual time and lifecycle testing                        | Core, Presentation; use `testImplementation`                 |
| `dialogue-cli`          | Standalone content validation and diagnostics             | Core, JSON; also distributed as a CLI ZIP                    |

## Read next

- [Quickstart: Kotlin, Java and source consumers](docs/quickstart.md)
- [Architecture and API map](docs/architecture.md)
- [Host contracts: scheduler, actions, input and cleanup](docs/host-contracts.md)
- [Minestom integration and matching runtimes](docs/minestom-integration.md)
- [CLI guide](dialogue-cli/README.md), [testkit guide](dialogue-testkit/README.md) and [JSON schemas](dialogue-json/src/main/resources/schemas)
- [Contributing, builds and distribution checks](CONTRIBUTING.md)
- [Historical native-client acceptance and explicit test waivers](docs/client-acceptance.md)

## License

Library code is [MIT](LICENSE). The bundled unchanged DejaVu Sans font retains its [font license](dialogue-presentation/src/main/resources/default-theme/FONT-LICENSE.txt); see [NOTICE](NOTICE). Purchased NPC models, LuxDialogues/Rivet assets and Grounds story content are not distributed.
