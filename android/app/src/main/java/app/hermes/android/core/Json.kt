package app.hermes.android.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Loose JSON access, mirroring the iOS app's JSONValue: the Hermes gateway returns rich,
 * evolving payloads; the app reads only what it needs.
 */
val JsonCodec = Json { ignoreUnknownKeys = true; isLenient = true }

fun parseJson(text: String): JsonElement? = try { JsonCodec.parseToJsonElement(text) } catch (_: Exception) { null }

operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)

/** String value; numbers and booleans are stringified (integral numbers without ".0"). */
val JsonElement?.str: String?
    get() {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        if (p.isString) return p.content
        p.booleanOrNull?.let { return if (it) "true" else "false" }
        val d = p.doubleOrNull ?: return p.content
        return if (d == Math.rint(d) && !d.isInfinite() && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toString()
    }

val JsonElement?.dbl: Double?
    get() {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return if (p.isString) p.content.toDoubleOrNull() else p.doubleOrNull
    }

val JsonElement?.int: Int? get() = dbl?.toInt()

val JsonElement?.bool: Boolean?
    get() {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull || p.isString) return null
        return p.booleanOrNull
    }

val JsonElement?.arr: List<JsonElement>? get() = (this as? JsonArray)
val JsonElement?.obj: Map<String, JsonElement>? get() = (this as? JsonObject)

/** Text content of an OpenAI-style message `content` (string or parts array). */
val JsonElement?.messageText: String
    get() = when (this) {
        is JsonPrimitive -> if (this is JsonNull) "" else content
        is JsonArray -> mapNotNull { p -> if (p["type"].str == "text") p["text"].str else null }.joinToString("")
        else -> ""
    }

/** Converts Kotlin values (maps, lists, primitives, JsonElements) to JSON. */
fun toJson(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    is Int -> JsonPrimitive(v)
    is Long -> JsonPrimitive(v)
    is Double -> JsonPrimitive(v)
    is Float -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Map<*, *> -> JsonObject(v.entries.associate { (k, value) -> k.toString() to toJson(value) })
    is Iterable<*> -> JsonArray(v.map { toJson(it) })
    is Array<*> -> JsonArray(v.map { toJson(it) })
    else -> JsonPrimitive(v.toString())
}

fun JsonElement.encode(): String = this.toString()

fun prettyJson(text: String): String {
    val el = parseJson(text) ?: return text
    return try { Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), el) } catch (_: Exception) { text }
}
