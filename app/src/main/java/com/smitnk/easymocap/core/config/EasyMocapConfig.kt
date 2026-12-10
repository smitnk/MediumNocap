package com.smitnk.easymocap.core.config

import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * Represents a motion-capture preset entry from EasyMocap's `config/mocap_index.yml`
 * (or a built-in Android preset such as `stick-figure-mono`).
 */
data class MocapPreset(
    val id: String,
    val comment: String,
    val dataConfigPath: String,
    val modelConfigPath: String,
    val expConfigPath: String,
    val optExp: Map<String, String> = emptyMap()
)

/**
 * YACS-compatible hierarchical configuration node faithfully porting EasyMocap's
 * `easymocap/config/yacs.py` (`CfgNode`).
 *
 * Supports dot-separated hierarchical lookups and mutations, recursive map merging,
 * CLI/preset key-value list overrides (`opt_exp` / `merge_from_list`), optional freezing,
 * and YAML serialization.
 */
class ConfigNode(private val map: MutableMap<String, Any?> = linkedMapOf()) {

    private var frozen: Boolean = false

    init {
        val entries = map.entries.toList()
        map.clear()
        for ((key, value) in entries) {
            map[key] = normalizeValue(value)
        }
    }

    /** Returns `true` if this node (and its children) are immutable. */
    fun isFrozen(): Boolean = frozen

    /** Recursively marks this node and all nested [ConfigNode] children as immutable. */
    fun freeze() {
        setImmutable(true)
    }

    /** Recursively marks this node and all nested [ConfigNode] children as mutable. */
    fun defrost() {
        setImmutable(false)
    }

    private fun setImmutable(immutable: Boolean) {
        frozen = immutable
        for (value in map.values) {
            if (value is ConfigNode) {
                value.setImmutable(immutable)
            }
        }
    }

    /** Returns top-level keys of this node in insertion order. */
    fun keys(): Set<String> = map.keys.toSet()

    /** Returns `true` if the dot-separated path exists in this node. */
    fun contains(dotPath: String): Boolean = getRaw(dotPath) != null

    /** Returns the raw value at [dotPath], or `null` if any segment is missing. */
    fun getRaw(dotPath: String): Any? {
        if (dotPath.isBlank()) return null
        val parts = dotPath.split('.')
        var current: Any? = this
        for (part in parts) {
            current = when (current) {
                is ConfigNode -> current.map[part]
                is Map<*, *> -> current[part]
                else -> return null
            }
            if (current == null) return null
        }
        return current
    }

    /** Returns the string value at [dotPath], or [default] if missing. */
    fun getString(dotPath: String, default: String = ""): String {
        val value = getRaw(dotPath) ?: return default
        return value.toString()
    }

    /** Returns the float value at [dotPath], or [default] if missing or non-numeric. */
    fun getFloat(dotPath: String, default: Float = 0f): Float {
        val value = getRaw(dotPath) ?: return default
        return when (value) {
            is Float -> value
            is Number -> value.toFloat()
            is String -> value.trim().toFloatOrNull() ?: default
            else -> default
        }
    }

    /** Returns the double value at [dotPath], or [default] if missing or non-numeric. */
    fun getDouble(dotPath: String, default: Double = 0.0): Double {
        val value = getRaw(dotPath) ?: return default
        return when (value) {
            is Double -> value
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull() ?: default
            else -> default
        }
    }

    /** Returns the integer value at [dotPath], or [default] if missing or non-numeric. */
    fun getInt(dotPath: String, default: Int = 0): Int {
        val value = getRaw(dotPath) ?: return default
        return when (value) {
            is Int -> value
            is Number -> value.toInt()
            is String -> {
                val trimmed = value.trim()
                trimmed.toIntOrNull() ?: trimmed.toDoubleOrNull()?.toInt() ?: default
            }
            else -> default
        }
    }

    /** Returns the boolean value at [dotPath], or [default] if missing or not boolean-like. */
    fun getBoolean(dotPath: String, default: Boolean = false): Boolean {
        val value = getRaw(dotPath) ?: return default
        return when (value) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            is String -> when (value.trim().lowercase()) {
                "true", "yes", "1", "on" -> true
                "false", "no", "0", "off" -> false
                else -> default
            }
            else -> default
        }
    }

    /** Returns a list of strings at [dotPath], or an empty list if missing. */
    fun getStringList(dotPath: String): List<String> {
        val value = getRaw(dotPath) as? List<*> ?: return emptyList()
        return value.mapNotNull { it?.toString() }
    }

    /** Returns a list of floats at [dotPath], or an empty list if missing. */
    fun getFloatList(dotPath: String): List<Float> {
        val value = getRaw(dotPath) as? List<*> ?: return emptyList()
        return value.mapNotNull { item ->
            when (item) {
                is Number -> item.toFloat()
                is String -> item.trim().toFloatOrNull()
                else -> null
            }
        }
    }

    /** Returns a list of integers at [dotPath], or an empty list if missing. */
    fun getIntList(dotPath: String): List<Int> {
        val value = getRaw(dotPath) as? List<*> ?: return emptyList()
        return value.mapNotNull { item ->
            when (item) {
                is Number -> item.toInt()
                is String -> item.trim().toIntOrNull() ?: item.trim().toDoubleOrNull()?.toInt()
                else -> null
            }
        }
    }

    /** Returns the child [ConfigNode] at [dotPath], or `null` if missing or not a map node. */
    fun getNode(dotPath: String): ConfigNode? {
        val value = getRaw(dotPath) ?: return null
        return when (value) {
            is ConfigNode -> value
            is Map<*, *> -> fromRawMap(value)
            else -> null
        }
    }

    /**
     * Sets [value] at the dot-separated [dotPath], creating intermediate [ConfigNode]s
     * as needed.
     */
    fun set(dotPath: String, value: Any?) {
        checkNotFrozen(dotPath)
        require(dotPath.isNotBlank()) { "Config dotPath must not be blank" }
        val parts = dotPath.split('.')
        var current = this
        for (i in 0 until parts.size - 1) {
            val part = parts[i]
            val existing = current.map[part]
            val next = when (existing) {
                is ConfigNode -> existing
                is Map<*, *> -> fromRawMap(existing).also { current.map[part] = it }
                else -> ConfigNode().also { current.map[part] = it }
            }
            next.checkNotFrozen(dotPath)
            current = next
        }
        current.map[parts.last()] = normalizeValue(value)
    }

    /**
     * Recursively merges [other] into this [ConfigNode], matching YACS `_merge_a_into_b`
     * semantics (including EasyMocap's `_no_merge_: true` directive).
     */
    fun mergeFromMap(other: Map<String, Any?>) {
        checkNotFrozen("<mergeFromMap>")
        if (other[NO_MERGE_KEY] == true) {
            map.clear()
        }
        for ((key, rawValue) in other) {
            if (key == NO_MERGE_KEY) continue
            val normalized = normalizeValue(rawValue)
            val existing = map[key]
            if (normalized is ConfigNode && existing is ConfigNode) {
                existing.mergeFromMap(normalized.map)
            } else {
                map[key] = deepCopyValue(normalized)
            }
        }
    }

    /** Recursively merges another [ConfigNode] into this node. */
    fun mergeFromNode(other: ConfigNode) {
        mergeFromMap(other.map)
    }

    /**
     * Merges a flat list of alternating `(dotKey, valueString)` pairs into this [ConfigNode],
     * matching EasyMocap's YACS `CfgNode.merge_from_list` and `opt_exp` overrides
     * (e.g. `listOf("args.stages.joints.loss.smoothposes.weight", "20.")`).
     *
     * Also supports EasyMocap's `_alias_` expansion map if present in this node.
     */
    fun mergeFromList(opts: List<String>) {
        checkNotFrozen("<mergeFromList>")
        require(opts.size % 2 == 0) {
            "Override list has odd length (${opts.size}); it must be key/value pairs: $opts"
        }

        val expanded = mutableListOf<Pair<String, String>>()
        val aliasNode = map.remove(ALIAS_KEY)
        val aliasMap: Map<String, List<String>> = when (aliasNode) {
            is ConfigNode -> aliasNode.map.mapValues { (_, v) -> toAliasTargets(v) }
            is Map<*, *> -> aliasNode.entries.associate { (k, v) -> k.toString() to toAliasTargets(v) }
            else -> emptyMap()
        }

        var idx = 0
        while (idx < opts.size) {
            val rawKey = opts[idx]
            val rawVal = opts[idx + 1]
            val aliasTargets = aliasMap[rawKey]
            if (!aliasTargets.isNullOrEmpty()) {
                for (target in aliasTargets) {
                    expanded.add(target to rawVal)
                }
            } else {
                expanded.add(rawKey to rawVal)
            }
            idx += 2
        }

        for ((fullKey, rawVal) in expanded) {
            val existing = getRaw(fullKey)
            val decoded = decodeOverrideValue(rawVal, existing)
            set(fullKey, decoded)
        }
    }

    /** Recursively converts this [ConfigNode] into a plain [LinkedHashMap]. */
    fun toMap(): Map<String, Any?> {
        val result = linkedMapOf<String, Any?>()
        for ((key, value) in map) {
            result[key] = unwrapValue(value)
        }
        return result
    }

    /** Returns a deep copy of this [ConfigNode]. */
    fun clone(): ConfigNode {
        val copy = ConfigNode()
        for ((key, value) in map) {
            copy.map[key] = deepCopyValue(value)
        }
        return copy
    }

    /** Serializes this [ConfigNode] into a block-style YAML string via SnakeYAML. */
    fun toYamlString(): String {
        val options = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isPrettyFlow = true
            indent = 2
        }
        val yaml = Yaml(options)
        return yaml.dump(toMap())
    }

    private fun checkNotFrozen(context: String) {
        check(!frozen) { "Attempted to modify frozen ConfigNode at '$context'" }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ConfigNode) return false
        return map == other.map
    }

    override fun hashCode(): Int = map.hashCode()

    override fun toString(): String = toYamlString()

    companion object {
        private const val NO_MERGE_KEY = "_no_merge_"
        private const val ALIAS_KEY = "_alias_"
        private val INT_REGEX = Regex("^-?\\d+$")
        private val FLOAT_REGEX = Regex("^-?((\\d+\\.\\d*|\\.\\d+)([eE][+-]?\\d+)?|\\d+[eE][+-]?\\d+)$")

        internal fun fromRawMap(raw: Map<*, *>): ConfigNode {
            val converted = linkedMapOf<String, Any?>()
            for ((k, v) in raw) {
                if (k != null) {
                    converted[k.toString()] = normalizeValue(v)
                }
            }
            return ConfigNode(converted)
        }

        private fun normalizeValue(value: Any?): Any? = when (value) {
            is ConfigNode -> value
            is Map<*, *> -> fromRawMap(value)
            is List<*> -> value.map { normalizeValue(it) }
            else -> value
        }

        private fun unwrapValue(value: Any?): Any? = when (value) {
            is ConfigNode -> value.toMap()
            is Map<*, *> -> value.entries.associate { (k, v) -> k.toString() to unwrapValue(v) }
            is List<*> -> value.map { unwrapValue(it) }
            else -> value
        }

        private fun deepCopyValue(value: Any?): Any? = when (value) {
            is ConfigNode -> value.clone()
            is Map<*, *> -> fromRawMap(value)
            is List<*> -> value.map { deepCopyValue(it) }
            else -> value
        }

        private fun toAliasTargets(value: Any?): List<String> = when (value) {
            is List<*> -> value.mapNotNull { it?.toString() }
            is String -> listOf(value)
            else -> emptyList()
        }

        /**
         * Decodes a string override value similarly to YACS `_decode_cfg_value` and
         * `_check_and_coerce_cfg_value_type`.
         */
        private fun decodeOverrideValue(raw: String, existing: Any?): Any? {
            val trimmed = raw.trim()

            // Coerce to existing leaf type when compatible
            when (existing) {
                is Boolean -> {
                    when (trimmed.lowercase()) {
                        "true" -> return true
                        "false" -> return false
                    }
                }
                is Int -> {
                    trimmed.toIntOrNull()?.let { return it }
                    trimmed.toDoubleOrNull()?.let { return it.toInt() }
                }
                is Long -> {
                    trimmed.toLongOrNull()?.let { return it }
                    trimmed.toDoubleOrNull()?.let { return it.toLong() }
                }
                is Float -> {
                    trimmed.toFloatOrNull()?.let { return it }
                }
                is Double -> {
                    trimmed.toDoubleOrNull()?.let { return it }
                }
            }

            // General literal decoding (booleans, numbers, YAML list/map literals, or plain string)
            if (trimmed.equals("true", ignoreCase = true)) return true
            if (trimmed.equals("false", ignoreCase = true)) return false
            if (INT_REGEX.matches(trimmed)) {
                return trimmed.toIntOrNull() ?: trimmed.toLongOrNull() ?: raw
            }
            if (FLOAT_REGEX.matches(trimmed)) {
                return trimmed.toDoubleOrNull() ?: raw
            }
            if ((trimmed.startsWith("[") && trimmed.endsWith("]")) ||
                (trimmed.startsWith("{") && trimmed.endsWith("}"))
            ) {
                return try {
                    val parsed = Yaml(SafeConstructor(LoaderOptions())).load<Any?>(trimmed)
                    normalizeValue(parsed)
                } catch (_: Exception) {
                    raw
                }
            }
            return raw
        }
    }
}
