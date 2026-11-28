package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.definition.ArgumentValue
import gg.grounds.dialogue.core.port.*
import gg.grounds.dialogue.core.text.*
import gg.grounds.dialogue.core.validation.*
import java.util.UUID
import java.util.concurrent.CompletableFuture
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class HostValueSnapshotTest {
    @Test
    fun catalogueBindingsAndValidationKeepSnapshotsAndProviderIdentity() {
        val rig = TestRig()
        val argumentSpecs =
            hashMapOf("count" to HostCatalog.ArgumentSpec(HostCatalog.Kind.NUMBER, true, false))
        val spec = HostCatalog.ProviderSpec(argumentSpecs, true)
        val speakers = hashSetOf("npc")
        val specs = hashMapOf("condition:test" to spec)
        val gestures = hashSetOf("wave")
        val capabilities = hashSetOf("camera")
        val catalog = HostCatalog("g", speakers, specs, specs, gestures, capabilities, true)
        val provider = ConditionProvider {
            CompletableFuture.completedFuture(ConditionProvider.ConditionResult.TRUE)
        }
        val providers = hashMapOf("condition:test" to provider)
        val bindings =
            HostBindings(
                "g",
                providers,
                emptyMap(),
                null,
                rig.bindings.texts,
                rig.bindings.renderer,
                rig.bindings.actors,
                capabilities,
            )
        argumentSpecs.clear()
        speakers.clear()
        specs.clear()
        gestures.clear()
        capabilities.clear()
        providers.clear()
        assertEquals(setOf("count"), spec.arguments.keys)
        assertTrue(spec.durable)
        assertEquals(setOf("npc"), catalog.speakers)
        assertSame(spec, catalog.conditions["condition:test"])
        assertSame(spec, catalog.actions["condition:test"])
        assertEquals(setOf("wave"), catalog.gestures)
        assertEquals(setOf("camera"), catalog.capabilities)
        assertTrue(catalog.durableOutcomes)
        assertSame(provider, bindings.conditions["condition:test"])
        assertSame(rig.bindings.texts, bindings.texts)
        assertSame(rig.bindings.renderer, bindings.renderer)
        assertSame(rig.bindings.actors, bindings.actors)
        assertNull(bindings.outcomes)
        assertEquals(setOf("camera"), bindings.capabilities)
        assertThrows<UnsupportedOperationException> { (spec.arguments as MutableMap).clear() }
        assertThrows<UnsupportedOperationException> { (catalog.speakers as MutableSet).clear() }
        assertThrows<UnsupportedOperationException> { (catalog.conditions as MutableMap).clear() }
        assertThrows<UnsupportedOperationException> { (bindings.conditions as MutableMap).clear() }
        assertThrows<UnsupportedOperationException> {
            (bindings.capabilities as MutableSet).clear()
        }
        val problems =
            arrayListOf(
                ValidationReport.Problem(
                    "x",
                    ValidationReport.Severity.WARNING,
                    null,
                    null,
                    null,
                    "warning",
                )
            )
        val report = ValidationReport(problems, rig.content)
        problems.clear()
        assertEquals(1, report.problems.size)
        assertTrue(report.isValid())
        assertSame(rig.content, report.validated)
        assertSame(rig.content.contentPin, rig.content.contentPin)
        assertThrows<UnsupportedOperationException> { (report.problems as MutableList).clear() }
    }

    @Test
    fun textCatalogAndRequestsKeepDeepSnapshotsAndNormalizedContext() {
        val locale = LocaleContext("EN-us", 7, "DE-de")
        assertEquals("en-US", locale.tag)
        assertEquals("de-DE", locale.fallbackTag)
        assertEquals(7, locale.revision)
        assertEquals(locale, LocaleContext("en-US", 7, "de-DE"))
        assertEquals(locale.hashCode(), LocaleContext("en-US", 7, "de-DE").hashCode())
        assertEquals("LocaleContext[tag=en-US, revision=7, fallbackTag=de-DE]", locale.toString())
        assertThrows<IllegalArgumentException> { LocaleContext("en", -1, "en") }
        assertThrows<java.util.IllformedLocaleException> { LocaleContext("", 0, "en") }
        val translations = hashMapOf("line" to "Hello")
        val locales = linkedMapOf("en" to translations)
        val catalog = TextCatalog(locales)
        val pin = catalog.contentPin()
        translations.clear()
        locales.clear()
        assertEquals(mapOf("en" to mapOf("line" to "Hello")), catalog.locales)
        assertEquals(pin, catalog.contentPin())
        assertThrows<UnsupportedOperationException> { (catalog.locales as MutableMap).clear() }
        assertThrows<UnsupportedOperationException> {
            (catalog.locales.getValue("en") as MutableMap).clear()
        }
        val arguments = hashMapOf<String, ArgumentValue>("count" to ArgumentValue.of(1L))
        val speakers = hashSetOf("npc")
        val token = CancellationToken()
        val session = UUID.randomUUID()
        val actor = ActorPort.ActorRequest(session, "player", 3, speakers, token, 41)
        val condition =
            ConditionProvider.ConditionRequest("condition:test", arguments, "player", 3, session, 5)
        val ref = ActionHandler.ActionRef(UUID.randomUUID(), null, "player", 3, session, 5)
        val action = ActionHandler.ActionRequest(ref, "action:test", arguments, true)
        val text = TextResolver.TextRequest("line", arguments, locale)
        arguments.clear()
        speakers.clear()
        assertEquals(setOf("npc"), actor.speakerIds)
        assertSame(token, actor.cancellation)
        assertEquals(session, actor.sessionId)
        assertEquals(41, actor.deadlineNanos)
        assertEquals(mapOf("count" to ArgumentValue.of(1L)), condition.arguments)
        assertEquals(condition.arguments, action.arguments)
        assertEquals(condition.arguments, text.arguments)
        assertSame(ref, action.reference)
        assertSame(locale, text.locale)
        assertTrue(action.durable)
        assertEquals("line", text.key)
        assertNull(TextResolver.TextRequest(null, emptyMap(), null).locale)
        assertThrows<UnsupportedOperationException> { (actor.speakerIds as MutableSet).clear() }
        assertThrows<UnsupportedOperationException> { (condition.arguments as MutableMap).clear() }
        assertThrows<UnsupportedOperationException> { (action.arguments as MutableMap).clear() }
        assertThrows<UnsupportedOperationException> { (text.arguments as MutableMap).clear() }
    }
}
