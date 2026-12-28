package com.nimbus.ai.runtime.server.wire

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.server.requests.MiniJson
import com.nimbus.ai.runtime.server.requests.ServerFailure

/** The JSON schema of a reply: which keywords docs/API.md allows, and whether an answer keeps to the schema. */
internal object ReplySchema {
    private val types = setOf("object", "array", "string", "number", "integer", "boolean", "null")
    private val keywords = setOf("type", "properties", "required", "items", "enum", "additionalProperties", "description", "title", "minItems", "maxItems")

    /** Refuses a schema with a keyword that the engine would not keep. */
    fun check(schema: String) = check(MiniJson(schema).parse(), "response_schema")

    private fun check(schema: Any?, where: String) {
        if (schema !is Map<*, *>) invalid("$where must be an object")
        schema.keys.firstOrNull { it !in keywords }?.let { unsupported("$it in response_schema") }
        typesOf(schema).firstOrNull { it !in types }?.let { unsupported("The type $it in response_schema") }
        if ("enum" in schema && (schema["enum"] as? List<*>).isNullOrEmpty()) invalid("enum in response_schema must be a list with values")
        if (schema["additionalProperties"] !in setOf(null, false)) unsupported("additionalProperties in response_schema other than false")
        listOf("minItems", "maxItems").forEach { if (it in schema && (schema[it] as? Long ?: -1) < 0) invalid("$it in response_schema must be a whole number") }
        val properties = schema["properties"] ?: emptyMap<String, Any?>()
        if (properties !is Map<*, *>) invalid("properties in response_schema must be an object")
        val required = schema["required"] ?: emptyList<Any?>()
        if (required !is List<*>) invalid("required in response_schema must be a list")
        required.firstOrNull { it !in properties }?.let { invalid("response_schema requires $it, but does not describe it") }
        properties.forEach { (name, value) -> check(value, "$name in response_schema") }
        if ("items" in schema) check(schema["items"], "items in response_schema")
    }

    /** True if [answer] is JSON that keeps to [schema]. */
    fun matches(answer: String, schema: String): Boolean =
        runCatching { matches(MiniJson(answer).parse(), MiniJson(schema).parse() as Map<*, *>) }.getOrDefault(false)

    private fun matches(value: Any?, schema: Map<*, *>): Boolean {
        val allowed = typesOf(schema)
        if (allowed.isNotEmpty() && allowed.none { isType(value, it) }) return false
        (schema["enum"] as? List<*>)?.let { choices -> if (choices.none { same(it, value) }) return false }
        if (value is Map<*, *>) {
            val properties = schema["properties"] as? Map<*, *> ?: emptyMap<String, Any?>()
            if ((schema["required"] as? List<*>).orEmpty().any { it !in value }) return false
            if (schema["additionalProperties"] == false && value.keys.any { it !in properties }) return false
            if (value.any { (name, item) -> (properties[name] as? Map<*, *>)?.let { !matches(item, it) } == true }) return false
        }
        if (value is List<*>) {
            if (value.size < (schema["minItems"] as? Long ?: 0) || value.size > (schema["maxItems"] as? Long ?: Long.MAX_VALUE)) return false
            (schema["items"] as? Map<*, *>)?.let { items -> if (value.any { !matches(it, items) }) return false }
        }
        return true
    }

    private fun typesOf(schema: Map<*, *>): List<Any?> = when (val type = schema["type"]) { null -> emptyList(); is List<*> -> type; else -> listOf(type) }

    private fun isType(value: Any?, type: Any?): Boolean = when (type) {
        "object" -> value is Map<*, *>
        "array" -> value is List<*>
        "string" -> value is String
        "number" -> value is Number
        "integer" -> value is Long || value is Double && value % 1.0 == 0.0
        "boolean" -> value is Boolean
        else -> value == null
    }

    private fun same(a: Any?, b: Any?) = if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b

    private fun invalid(message: String): Nothing = throw ServerFailure(NimbusErrorCode.INVALID_REQUEST, message)
    private fun unsupported(what: String): Nothing = throw ServerFailure(NimbusErrorCode.UNSUPPORTED_OPTION, "$what is not supported")
}
