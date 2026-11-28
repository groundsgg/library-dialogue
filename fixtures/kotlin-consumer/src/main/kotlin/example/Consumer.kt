package example

import gg.grounds.dialogue.core.definition.ArgumentValue
import gg.grounds.dialogue.core.definition.DialogueBuilder
import gg.grounds.dialogue.core.definition.DialogueDefinition
import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.core.text.ResolvedText
import gg.grounds.dialogue.core.text.TextCatalog
import gg.grounds.dialogue.core.validation.*
import gg.grounds.dialogue.json.DialogueJsonCodec
import gg.grounds.dialogue.presentation.*
import java.time.Duration

fun main() {
    val defaults = PresentationPreferences()
    check(defaults == PresentationPreferences.defaults())
    check(defaults.surfaceKey == "hud")
    check(defaults.graphemeDelay == Duration.ofMillis(35))
    check(!defaults.reducedMotion && defaults.effects.isEmpty())
    val preferences = PresentationPreferences(reducedMotion = true, surfaceKey = "npc")
    check(preferences.surfaceKey == "npc" && preferences.reducedMotion)
    check(preferences.graphemeDelay == Duration.ofMillis(35) && preferences.effects.isEmpty())
    val definition =
        DialogueBuilder.dialogue("consumer:kotlin")
            .node("start", DialogueDefinition.Message("npc", "line", null, emptyList(), "end"))
            .node("end", DialogueDefinition.End("completed"))
            .build()
    check(definition.id == "consumer:kotlin" && definition.entry == "start")
    check(definition.nodes.keys.toList() == listOf("start", "end"))
    val message = definition.nodes.getValue("start") as DialogueDefinition.Message
    check(message.text == "line" && message.next == "end" && message.gesture == null)
    val required = hashSetOf("camera")
    val capabilities = DialogueDefinition.Capabilities(required, emptySet())
    required.clear()
    check(capabilities.required == setOf("camera"))
    check(
        runCatching { (capabilities.required as MutableSet).clear() }.exceptionOrNull()
            is UnsupportedOperationException
    )
    val number = ArgumentValue.Number(java.math.BigDecimal("12.300"))
    check(number.value == java.math.BigDecimal("12.3"))
    check(number == ArgumentValue.Number(java.math.BigDecimal("12.3")))
    val texts = TextCatalog(mapOf("en" to mapOf("line" to "Hello Kotlin")))
    val catalog =
        HostCatalog("public", setOf("npc"), emptyMap(), emptyMap(), emptySet(), emptySet(), false)
    val report =
        DialogueValidator().validate(definition, texts, catalog, ValidationLimits.defaults())
    check(report.isValid()) { report.problems.toString() }
    val localeContext = gg.grounds.dialogue.core.text.LocaleContext("EN-us", 7, "DE-de")
    check(
        localeContext.tag == "en-US" &&
            localeContext.fallbackTag == "de-DE" &&
            localeContext.revision == 7L
    )
    check(catalog.generation == "public" && catalog.speakers == setOf("npc"))
    check(texts.locales.getValue("en").getValue("line") == "Hello Kotlin")
    check(report.validated?.definition === definition && report.problems.isEmpty())
    val textRequest =
        gg.grounds.dialogue.core.text.TextResolver.TextRequest("line", emptyMap(), localeContext)
    check(
        textRequest.key == "line" &&
            textRequest.arguments.isEmpty() &&
            textRequest.locale === localeContext
    )
    val codec = DialogueJsonCodec()
    val decoded =
        codec.decode(
            codec.encode(definition),
            mapOf("en" to """{"line":"Hello Kotlin"}""".toByteArray()),
            """{"schemaVersion":1,"generation":"public","speakers":["npc"],"conditions":{},"actions":{},"gestures":[],"capabilities":[],"durableOutcomes":false}"""
                .toByteArray(),
        )
    check(decoded.isValid()) { decoded.problems().toString() }
    check(checkNotNull(decoded.validated()).contentPin == checkNotNull(report.validated).contentPin)
    val layout =
        TextLayout()
            .layout(
                ResolvedText("Hello Kotlin", "en"),
                FontMetrics.defaults(),
                TextLayout.TextLimits(320.0, 3),
            )
    check(layout.isValid()) { layout.problem().orEmpty() }
    check(layout.visible(5).single() == "Hello")
    for (type in
        listOf(
            DialogueBuilder::class.java,
            DialogueJsonCodec::class.java,
            DialoguePresenter::class.java,
        )) {
        val origin = type.protectionDomain.codeSource.location
        check(origin.path.endsWith(".jar")) { "Composite/class-directory origin: $origin" }
        println("MAVEN_ORIGIN ${type.name} $origin")
    }
    println("CONSUMER_OK kotlin")
}
