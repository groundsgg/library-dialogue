package gg.grounds.dialogue.json

import gg.grounds.dialogue.core.validation.ValidationLimits
import gg.grounds.dialogue.core.validation.ValidationReport.Problem
import gg.grounds.dialogue.core.validation.ValidationReport.Severity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Reader failures must reach every facade entry point without losing diagnostic context. */
internal class JsonReaderBoundaryTest {
    @Test
    fun duplicateKeysKeepTheirCompleteDiagnosticAcrossDefinitionLocaleAndHost() {
        val duplicate = bytes("""{"outer":{"same":1,"same":2}}""")
        val codec = DialogueJsonCodec()
        val context = codec.prepareContext(texts, host).context!!
        assertEquals(
            listOf(
                problem("JSON_DUPLICATE_KEY", "dialogue.json", "$.outer.same", "Duplicate key same")
            ),
            codec.decodeDefinition(duplicate, context).problems,
        )
        assertEquals(
            listOf(
                problem("JSON_DUPLICATE_KEY", "texts/en.json", "$.outer.same", "Duplicate key same")
            ),
            codec.prepareContext(mapOf("en" to duplicate), host).problems,
        )
        assertEquals(
            listOf(
                problem(
                    "JSON_DUPLICATE_KEY",
                    "context/host-catalog.json",
                    "$.outer.same",
                    "Duplicate key same",
                )
            ),
            codec.prepareContext(texts, duplicate).problems,
        )
        // No token/key state from a failed parse may survive the next call.
        assertTrue(codec.decode(definition, texts, host).isValid())
    }

    @Test
    fun trailingDataKeepsItsCompleteDiagnosticAcrossDefinitionLocaleAndHost() {
        // Strict Gson rejects the second root while peeking, before the explicit trailing-data
        // check.
        val secondLine =
            "Use JsonReader.setStrictness(Strictness.LENIENT) to accept malformed JSON at line 2 column 2 path $\n" +
                "See https://github.com/google/gson/blob/main/Troubleshooting.md#malformed-json"
        val firstLine =
            "Use JsonReader.setStrictness(Strictness.LENIENT) to accept malformed JSON at line 1 column 18 path $\n" +
                "See https://github.com/google/gson/blob/main/Troubleshooting.md#malformed-json"
        val codec = DialogueJsonCodec()
        val context = codec.prepareContext(texts, host).context!!
        assertEquals(
            listOf(problem("JSON_INVALID", "dialogue.json", "/", secondLine)),
            codec.decodeDefinition(bytes(DialogueJsonCodecTest.SOURCE + "{}"), context).problems,
        )
        assertEquals(
            listOf(problem("JSON_INVALID", "texts/en.json", "/", firstLine)),
            codec.prepareContext(mapOf("en" to bytes("""{"line":"Hello"}{}""")), host).problems,
        )
        assertEquals(
            listOf(problem("JSON_INVALID", "context/host-catalog.json", "/", secondLine)),
            codec.prepareContext(texts, bytes(DialogueJsonCodecTest.HOST + "{}")).problems,
        )
    }

    @Test
    fun byteUnicodeAndNumberFailuresKeepTheirCompleteDiagnostic() {
        val codec = DialogueJsonCodec()
        val context = codec.prepareContext(texts, host).context!!
        listOf(
                byteArrayOf(0xc3.toByte(), 0x28) to
                    problem("JSON_INVALID", "dialogue.json", "/", "Input length = 1"),
                bytes("\ufeff{}") to
                    problem("UTF8_BOM", "dialogue.json", "/", "UTF-8 BOM is not accepted"),
                bytes("""{"id":"\ud800"}""") to
                    problem(
                        "UNICODE_INVALID",
                        "dialogue.json",
                        "$.id",
                        "Unpaired Unicode surrogate",
                    ),
                bytes("""{"n":01}""") to
                    problem("JSON_INVALID", "dialogue.json", "/", "Invalid JSON number"),
                bytes("""{"n":1e309}""") to
                    problem(
                        "NUMBER_LIMIT",
                        "dialogue.json",
                        "/",
                        "Numeric precision/exponent exceeded",
                    ),
                bytes("{\"n\":" + "1".repeat(441) + "}") to
                    problem("NUMBER_LIMIT", "dialogue.json", "/", "Oversized number token"),
            )
            .forEach { (input, expected) ->
                assertEquals(listOf(expected), codec.decodeDefinition(input, context).problems)
            }
    }

    @Test
    fun customBudgetsAndPreparedPolicyKeepTheirCompleteDiagnostic() {
        val defaults = ValidationLimits.defaults()
        val tinyDefinition = DialogueJsonCodec(defaults.copy(definitionBytes = 1))
        assertEquals(
            listOf(problem("CONTENT_LIMIT", "dialogue.json", "/", "Input byte limit exceeded")),
            tinyDefinition.decode(definition, texts, host).problems,
        )
        val shallow = DialogueJsonCodec(defaults.copy(depth = 1))
        assertEquals(
            listOf(
                problem("JSON_DEPTH", "dialogue.json", "$.x[0]", "JSON nesting budget exceeded")
            ),
            shallow.decodeDefinition(bytes("""{"x":[0]}"""), shallowContext()).problems,
        )
        assertEquals(
            listOf(problem("CONTENT_LIMIT", "texts/en.json", "/", "Input byte limit exceeded")),
            DialogueJsonCodec(defaults.copy(textFileBytes = 1))
                .prepareContext(texts, host)
                .problems,
        )
        assertEquals(
            listOf(problem("TEXT_PACKAGE_LIMIT", "texts", "/", "Text package exceeds budget")),
            DialogueJsonCodec(defaults.copy(textPackageBytes = 1))
                .prepareContext(texts, host)
                .problems,
        )
        assertEquals(
            listOf(problem("LOCALE_LIMIT", "texts", "/", "Too many text files")),
            DialogueJsonCodec(defaults.copy(locales = 1))
                .prepareContext(texts + ("de" to bytes("{}")), host)
                .problems,
        )
        val context = DialogueJsonCodec().prepareContext(texts, host).context!!
        assertEquals(
            listOf(
                problem(
                    "CONTEXT_POLICY_MISMATCH",
                    "context",
                    "/",
                    "Prepared context uses different validation limits",
                )
            ),
            tinyDefinition.decodeDefinition(definition, context).problems,
        )
    }

    @Test
    fun mapperFailuresRetainFileRebindingAndDecodedNodeIdentity() {
        assertEquals(
            listOf(
                problem(
                    "FIELD_UNKNOWN",
                    "context/host-catalog.json",
                    "/extra",
                    "Unknown field extra",
                )
            ),
            DialogueJsonCodec()
                .prepareContext(
                    texts,
                    bytes(
                        DialogueJsonCodecTest.HOST.replace(
                            "\"schemaVersion\":",
                            "\"extra\":0,\"schemaVersion\":",
                        )
                    ),
                )
                .problems,
        )
        assertEquals(
            listOf(problem("CONTEXT_INVALID", "texts/en.json", "/", "Expected string")),
            DialogueJsonCodec()
                .prepareContext(mapOf("en" to bytes("""{"line":true}""")), host)
                .problems,
        )
        val source =
            DialogueJsonCodecTest.SOURCE.replace("\"start\"", "\"a/b~c\"")
                .replace("\"next\":\"end\"", "\"next\":\"end\",\"choices\":[]")
        assertEquals(
            listOf(
                problem(
                    "MESSAGE_SHAPE",
                    "dialogue.json",
                    "/nodes/a~1b~0c/nodes",
                    "Message requires exactly one of choices or next",
                    "a/b~c",
                )
            ),
            DialogueJsonCodec().decode(bytes(source), texts, host).problems,
        )
    }

    private fun shallowContext(): DialogueJsonCodec.PreparedContext =
        DialogueJsonCodec(ValidationLimits.defaults().copy(depth = 1))
            .prepareContext(
                emptyMap(),
                bytes(
                    """{"schemaVersion":1,"generation":"v1","speakers":[],"conditions":{},"actions":{},"gestures":[],"capabilities":[],"durableOutcomes":false}"""
                ),
            )
            .context!!

    private fun problem(
        code: String,
        file: String,
        path: String,
        message: String,
        node: String? = null,
    ): Problem = Problem(code, Severity.ERROR, file, path, node, message)

    private fun bytes(value: String): ByteArray = DialogueJsonCodecTest.bytes(value)

    private val definition = bytes(DialogueJsonCodecTest.SOURCE)
    private val texts = mapOf("en" to bytes("""{"line":"Hello"}"""))
    private val host = bytes(DialogueJsonCodecTest.HOST)
}
