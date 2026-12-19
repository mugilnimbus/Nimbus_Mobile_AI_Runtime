package com.nimbus.ai.runtime

/**
 * Turns a reply JSON schema into a llama.cpp GBNF grammar, so the NPU engine can only write
 * replies of that shape. LiteRT-LM takes the schema itself; GenieX takes only a grammar.
 *
 * Supported: anyOf, oneOf, type (object, array, string, number, integer, boolean, null),
 * properties, required, additionalProperties, items, enum, const. Properties are written in
 * the schema's own order. Anything else returns null, and the request runs on the GPU engine,
 * which enforces the full schema.
 */
object JsonSchemaGrammar {
    fun toGbnf(schema: String): String? = runCatching {
        val root = MiniJson(schema).parse()
        Builder().apply { rules["root"] = value(root, "root") }.render()
    }.getOrNull()

    private class Unsupported(keyword: String) : IllegalArgumentException(keyword)

    private class Builder {
        val rules = linkedMapOf<String, String>()
        private var counter = 0

        fun render(): String {
            val out = StringBuilder()
            // root first, then the rules in the order they were made.
            (listOfNotNull(rules["root"]?.let { "root" to it }) + rules.filterKeys { it != "root" }.toList())
                .forEach { (name, body) -> out.append(name).append(" ::= ").append(body).append('\n') }
            out.append(PRIMITIVES)
            return out.toString()
        }

        private fun rule(hint: String, body: String): String {
            val name = "${hint.filter { it.isLetterOrDigit() }.lowercase().ifEmpty { "r" }.take(24)}-${counter++}"
            rules[name] = body
            return name
        }

        fun value(node: Any?, hint: String): String {
            if (node !is Map<*, *>) throw Unsupported("schema must be an object")
            val keys = node.keys.map { it as String }.toSet()
            val unsupported = keys - SUPPORTED
            if (unsupported.isNotEmpty()) throw Unsupported(unsupported.first())
            node["const"]?.let { return literal(it) }
            if ("const" in keys) return literal(null)
            (node["enum"] as? List<*>)?.let { values -> return values.joinToString(" | ", "(", ")") { literal(it) } }
            ((node["anyOf"] ?: node["oneOf"]) as? List<*>)?.let { options ->
                return options.mapIndexed { i, option -> rule("$hint-option$i", value(option, "$hint$i")) }.joinToString(" | ", "(", ")")
            }
            return when (val type = node["type"]) {
                null -> "value"
                is List<*> -> type.joinToString(" | ", "(", ")") { typed(it as String, node, hint) }
                else -> typed(type as String, node, hint)
            }
        }

        private fun typed(type: String, node: Map<*, *>, hint: String): String = when (type) {
            "string" -> "string"
            "number" -> "number"
            "integer" -> "integer"
            "boolean" -> "boolean"
            "null" -> "null"
            "array" -> node["items"]?.let { items ->
                val item = rule("$hint-item", value(items, "${hint}item"))
                "\"[\" ws ( $item ( \",\" ws $item )* )? \"]\" ws"
            } ?: "array"
            "object" -> objectRule(node, hint)
            else -> throw Unsupported("type $type")
        }

        private fun objectRule(node: Map<*, *>, hint: String): String {
            val properties = node["properties"] as? Map<*, *>
            if (properties.isNullOrEmpty()) {
                if (node["additionalProperties"] == false) return "\"{\" ws \"}\" ws"
                return "object"
            }
            if (node["additionalProperties"] != false && node.containsKey("additionalProperties")) throw Unsupported("additionalProperties schema")
            val required = (node["required"] as? List<*>)?.map { it as String }?.toSet().orEmpty()
            val unknown = required - properties.keys.map { it as String }.toSet()
            if (unknown.isNotEmpty()) throw Unsupported("required ${unknown.first()}")
            // Required properties are written first, in schema order, then the optional ones, each optional.
            val ordered = properties.entries.map { (key, schema) ->
                val name = key as String
                Triple(name, "${jsonString(name)} ws \":\" ws ${rule("$hint-$name", value(schema, name))}", name in required)
            }
            val first = ordered.filter { it.third }
            val optional = ordered.filterNot { it.third }
            val body = StringBuilder("\"{\" ws ")
            if (first.isEmpty()) {
                // No required property: any one optional property may open the object.
                body.append("( ")
                optional.forEachIndexed { i, (_, member, _) ->
                    if (i > 0) body.append(" | ")
                    body.append(member)
                    optional.drop(i + 1).forEach { (_, later, _) -> body.append(" ( \",\" ws $later )?") }
                }
                body.append(" )?")
            } else {
                body.append(first.joinToString(" \",\" ws ") { it.second })
                optional.forEach { (_, member, _) -> body.append(" ( \",\" ws $member )?") }
            }
            body.append(" \"}\" ws")
            return body.toString()
        }

        private fun literal(value: Any?): String = when (value) {
            null -> "\"null\" ws"
            is String -> "${jsonString(value)} ws"
            is Boolean, is Number -> "\"$value\" ws"
            else -> throw Unsupported("complex literal")
        }

        /** A GBNF terminal that matches [text] written as a JSON string. */
        private fun jsonString(text: String): String {
            val json = buildString {
                append('"')
                text.forEach { c ->
                    when (c) {
                        '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\t' -> append("\\t")
                        else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
                    }
                }
                append('"')
            }
            return "\"" + json.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }

        companion object {
            val SUPPORTED = setOf(
                "type", "properties", "required", "additionalProperties", "items", "enum", "const", "anyOf", "oneOf",
                "description", "title", "\$schema"
            )
            const val PRIMITIVES = """value ::= object | array | string | number | boolean | null
object ::= "{" ws ( string ":" ws value ( "," ws string ":" ws value )* )? "}" ws
array ::= "[" ws ( value ( "," ws value )* )? "]" ws
string ::= "\"" ( [^"\\\x7F\x00-\x1F] | "\\" ( ["\\/bfnrt] | "u" [0-9a-fA-F]{4} ) )* "\"" ws
number ::= "-"? ( "0" | [1-9] [0-9]{0,15} ) ( "." [0-9]{1,16} )? ( [eE] [-+]? ( "0" | [1-9] [0-9]{0,15} ) )? ws
integer ::= "-"? ( "0" | [1-9] [0-9]{0,15} ) ws
boolean ::= ( "true" | "false" ) ws
null ::= "null" ws
ws ::= | " " | "\n" [ \t]{0,20}
"""
        }
    }
}

/** A small JSON reader that keeps object keys in document order, unlike some JSONObject builds. */
internal class MiniJson(private val text: String) {
    private var i = 0

    fun parse(): Any? {
        val value = readValue()
        skipWs()
        require(i == text.length) { "Trailing text in JSON" }
        return value
    }

    private fun skipWs() { while (i < text.length && text[i].isWhitespace()) i++ }

    private fun readValue(): Any? {
        skipWs()
        require(i < text.length) { "Unexpected end of JSON" }
        return when (val c = text[i]) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> if (c == '-' || c.isDigit()) readNumber() else throw IllegalArgumentException("Bad JSON at $i")
        }
    }

    private fun word(w: String, value: Any?): Any? {
        require(text.startsWith(w, i)) { "Bad JSON at $i" }
        i += w.length
        return value
    }

    private fun readObject(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        i++
        skipWs()
        if (text.getOrNull(i) == '}') { i++; return map }
        while (true) {
            skipWs()
            val key = readString()
            skipWs()
            require(text.getOrNull(i) == ':') { "Expected : at $i" }
            i++
            map[key] = readValue()
            skipWs()
            when (text.getOrNull(i)) {
                ',' -> i++
                '}' -> { i++; return map }
                else -> throw IllegalArgumentException("Expected , or } at $i")
            }
        }
    }

    private fun readArray(): List<Any?> {
        val list = mutableListOf<Any?>()
        i++
        skipWs()
        if (text.getOrNull(i) == ']') { i++; return list }
        while (true) {
            list += readValue()
            skipWs()
            when (text.getOrNull(i)) {
                ',' -> i++
                ']' -> { i++; return list }
                else -> throw IllegalArgumentException("Expected , or ] at $i")
            }
        }
    }

    private fun readString(): String {
        require(text.getOrNull(i) == '"') { "Expected string at $i" }
        i++
        val out = StringBuilder()
        while (true) {
            val c = text.getOrNull(i++) ?: throw IllegalArgumentException("Unterminated string")
            when (c) {
                '"' -> return out.toString()
                '\\' -> when (val e = text.getOrNull(i++)) {
                    'n' -> out.append('\n'); 't' -> out.append('\t'); 'r' -> out.append('\r')
                    'b' -> out.append('\b'); 'f' -> out.append('\u000c')
                    'u' -> { out.append(text.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                    null -> throw IllegalArgumentException("Bad escape")
                    else -> out.append(e)
                }
                else -> out.append(c)
            }
        }
    }

    private fun readNumber(): Number {
        val start = i
        while (i < text.length && (text[i].isDigit() || text[i] in "+-.eE")) i++
        val raw = text.substring(start, i)
        return raw.toLongOrNull() ?: raw.toDouble()
    }
}
