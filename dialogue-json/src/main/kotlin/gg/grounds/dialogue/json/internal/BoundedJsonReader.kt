package gg.grounds.dialogue.json.internal

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import gg.grounds.dialogue.core.InternalDialogueApi
import gg.grounds.dialogue.core.validation.DialogueValidator
import gg.grounds.dialogue.core.validation.ValidationLimits
import java.io.IOException
import java.io.StringReader
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Strict bounded byte, lexical and JSON tree admission; parsing state is call-local. */
@InternalDialogueApi
internal class BoundedJsonReader(private val limits: ValidationLimits) {
    fun parse(bytes: ByteArray, max: Int, file: String): JsonElement {
        if (bytes.size > max)
            throw DecodeFailure("CONTENT_LIMIT", file, "/", "Input byte limit exceeded")
        try {
            val source =
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            if (source.startsWith('\ufeff')) {
                throw DecodeFailure("UTF8_BOM", file, "/", "UTF-8 BOM is not accepted")
            }
            val reader = JsonReader(StringReader(normalizeNumbers(source, file)))
            reader.strictness = Strictness.STRICT
            val result = read(reader, 0, file)
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw DecodeFailure("TRAILING_DATA", file, reader.path, "Trailing JSON data")
            }
            return result
        } catch (failure: DecodeFailure) {
            throw failure
        } catch (failure: IOException) {
            throw DecodeFailure("JSON_INVALID", file, "/", failure.message ?: "Invalid JSON")
        } catch (failure: RuntimeException) {
            throw DecodeFailure("JSON_INVALID", file, "/", failure.message ?: "Invalid JSON")
        }
    }

    @Throws(IOException::class)
    private fun read(reader: JsonReader, depth: Int, file: String): JsonElement {
        if (depth > limits.depth) {
            throw DecodeFailure("JSON_DEPTH", file, reader.path, "JSON nesting budget exceeded")
        }
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val result = JsonObject()
                val keys = HashSet<String>()
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    unicode(name, file, reader.path)
                    if (!keys.add(name)) {
                        throw DecodeFailure(
                            "JSON_DUPLICATE_KEY",
                            file,
                            reader.path,
                            "Duplicate key $name",
                        )
                    }
                    result.add(name, read(reader, depth + 1, file))
                }
                reader.endObject()
                result
            }
            JsonToken.BEGIN_ARRAY -> {
                val result = JsonArray()
                reader.beginArray()
                while (reader.hasNext()) result.add(read(reader, depth + 1, file))
                reader.endArray()
                result
            }
            JsonToken.STRING -> {
                val value = reader.nextString()
                unicode(value, file, reader.path)
                JsonPrimitive(value)
            }
            JsonToken.NUMBER -> {
                val token = reader.nextString()
                if (token.length > 440) {
                    throw DecodeFailure("NUMBER_LIMIT", file, reader.path, "Oversized number token")
                }
                val number = BigDecimal(token).stripTrailingZeros()
                if (
                    number.precision() > 128 ||
                        kotlin.math.abs(number.precision().toLong() - number.scale() - 1) > 308
                ) {
                    throw DecodeFailure(
                        "NUMBER_LIMIT",
                        file,
                        reader.path,
                        "Numeric precision/exponent exceeded",
                    )
                }
                JsonPrimitive(number)
            }
            JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
            JsonToken.NULL -> {
                reader.nextNull()
                JsonNull.INSTANCE
            }
            else -> throw DecodeFailure("JSON_INVALID", file, reader.path, "Expected a JSON value")
        }
    }

    // Gson's long accumulator can misclassify valid large integers ending in zeros.
    // Normalize only lexically valid JSON number tokens; strict structural parsing stays
    // enabled.
    private fun normalizeNumbers(source: String, file: String): String {
        val result = StringBuilder(source.length)
        var quoted = false
        var escaped = false
        var index = 0
        while (index < source.length) {
            val character = source[index]
            if (quoted) {
                result.append(character)
                index++
                if (escaped) escaped = false
                else if (character == '\\') escaped = true else if (character == '"') quoted = false
                continue
            }
            if (character == '"') {
                quoted = true
                result.append(character)
                index++
                continue
            }
            if (character == '-' || character in '0'..'9') {
                var end = index + 1
                while (end < source.length && source[end] !in " \t\r\n,]}:{") end++
                val token = source.substring(index, end)
                if (token.length > 440) {
                    throw DecodeFailure("NUMBER_LIMIT", file, "/", "Oversized number token")
                }
                if (
                    !token.matches(Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?"))
                ) {
                    throw DecodeFailure("JSON_INVALID", file, "/", "Invalid JSON number")
                }
                val number = BigDecimal(token).stripTrailingZeros()
                if (
                    number.precision() > 128 ||
                        kotlin.math.abs(number.precision().toLong() - number.scale() - 1) > 308
                ) {
                    throw DecodeFailure(
                        "NUMBER_LIMIT",
                        file,
                        "/",
                        "Numeric precision/exponent exceeded",
                    )
                }
                result.append(number.toString())
                index = end
            } else {
                result.append(character)
                index++
            }
        }
        return result.toString()
    }

    private fun unicode(value: String, file: String, path: String) {
        if (!DialogueValidator.validUnicode(value)) {
            throw DecodeFailure("UNICODE_INVALID", file, path, "Unpaired Unicode surrogate")
        }
    }

    @InternalDialogueApi
    internal class DecodeFailure(
        val code: String,
        val file: String,
        val path: String,
        message: String,
    ) : RuntimeException(message)
}
