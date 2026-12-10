package com.smitnk.easymocap.core.config

import android.content.res.AssetManager
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.File

/**
 * Loads EasyMocap YAML configuration files and `config/mocap_index.yml` presets
 * using SnakeYAML, mirroring `easymocap/config/yacs.py` and `apps/mocap/run.py`.
 */
object ConfigLoader {

    const val MOCAP_INDEX_ASSET_PATH: String = "easymocap/config/mocap_index.yml"
    const val STICK_FIGURE_MONO_ID: String = "stick-figure-mono"

    /** Built-in lightweight monocular stick-figure preset for fast on-device Android capture. */
    val BUILTIN_STICK_FIGURE_PRESET: MocapPreset = MocapPreset(
        id = STICK_FIGURE_MONO_ID,
        comment = "Monocular 2D/3D stick-figure skeleton capture without SMPL mesh fitting",
        dataConfigPath = "config/data/multivideo.yml",
        modelConfigPath = "builtin/stick_figure.yml",
        expConfigPath = "builtin/stick_figure_mono.yml",
        optExp = emptyMap()
    )

    private fun newSafeYaml(): Yaml = Yaml(SafeConstructor(LoaderOptions()))

    /**
     * Parses a YAML document string into a hierarchical [ConfigNode].
     * Returns an empty [ConfigNode] if [yamlText] is blank or evaluates to null.
     */
    fun parseYaml(yamlText: String): ConfigNode {
        if (yamlText.isBlank()) return ConfigNode()
        val loaded = newSafeYaml().load<Any?>(yamlText) ?: return ConfigNode()
        return when (loaded) {
            is Map<*, *> -> ConfigNode.fromRawMap(loaded)
            else -> throw IllegalArgumentException(
                "Expected YAML root to be a mapping, but got ${loaded::class.java.simpleName}"
            )
        }
    }

    /**
     * Parses EasyMocap's `config/mocap_index.yml` text into a list of [MocapPreset] entries,
     * preserving declaration order and extracting `comment`, `data`, `model`, `exp`, and `opt_exp`.
     */
    fun parseMocapIndex(yamlText: String): List<MocapPreset> {
        if (yamlText.isBlank()) return emptyList()
        val loaded = newSafeYaml().load<Any?>(yamlText) ?: return emptyList()
        val rootMap = loaded as? Map<*, *>
            ?: throw IllegalArgumentException(
                "Expected mocap_index.yml root to be a mapping, got ${loaded::class.java.simpleName}"
            )

        val presets = mutableListOf<MocapPreset>()
        for ((rawId, rawEntry) in rootMap) {
            val id = rawId?.toString()?.trim().orEmpty()
            val entry = rawEntry as? Map<*, *> ?: continue
            if (id.isEmpty()) continue

            val comment = entry["comment"]?.toString().orEmpty()
            val dataConfigPath = entry["data"]?.toString().orEmpty()
            val modelConfigPath = entry["model"]?.toString().orEmpty()
            val expConfigPath = entry["exp"]?.toString().orEmpty()
            val optExp = parseOptExp(entry["opt_exp"])

            presets.add(
                MocapPreset(
                    id = id,
                    comment = comment,
                    dataConfigPath = dataConfigPath,
                    modelConfigPath = modelConfigPath,
                    expConfigPath = expConfigPath,
                    optExp = optExp
                )
            )
        }
        return presets
    }

    /**
     * Loads a YAML configuration [file] from disk into a [ConfigNode].
     * If top-level `parent` or `parents` keys reference existing sibling/relative YAML files
     * (following YACS `merge_from_file`), merges them before applying the child file's values.
     */
    fun loadFromFile(file: File): ConfigNode {
        return loadFromFileInternal(file, mutableSetOf())
    }

    /**
     * Loads all presets from `easymocap/config/mocap_index.yml` in Android [AssetManager]
     * and appends the built-in `stick-figure-mono` preset.
     */
    fun loadPresetsFromAssets(assetManager: AssetManager): List<MocapPreset> {
        val yamlText = assetManager.open(MOCAP_INDEX_ASSET_PATH)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        val presets = parseMocapIndex(yamlText).toMutableList()
        if (presets.none { it.id == STICK_FIGURE_MONO_ID }) {
            presets.add(BUILTIN_STICK_FIGURE_PRESET)
        }
        return presets
    }

    private fun loadFromFileInternal(file: File, visited: MutableSet<String>): ConfigNode {
        val canonicalPath = file.canonicalPath
        if (!visited.add(canonicalPath)) {
            return ConfigNode()
        }

        val child = parseYaml(file.readText(Charsets.UTF_8))
        val merged = ConfigNode()

        // YACS top-level `parent` inheritance
        val parentPath = child.getRaw("parent")?.toString()
        if (!parentPath.isNullOrBlank() && !parentPath.equals("none", ignoreCase = true)) {
            resolveRelativeFile(file, parentPath)?.let { parentFile ->
                merged.mergeFromNode(loadFromFileInternal(parentFile, visited))
            }
        }

        // YACS top-level `parents` list inheritance
        val parentList = child.getStringList("parents")
        if (parentList.isNotEmpty()) {
            for (p in parentList) {
                resolveRelativeFile(file, p)?.let { parentFile ->
                    merged.mergeFromNode(loadFromFileInternal(parentFile, visited))
                }
            }
        }

        merged.mergeFromNode(child)
        return merged
    }

    private fun resolveRelativeFile(baseFile: File, referencedPath: String): File? {
        val direct = File(referencedPath)
        if (direct.isFile) return direct
        val sibling = baseFile.parentFile?.let { File(it, referencedPath) }
        if (sibling != null && sibling.isFile) return sibling
        return null
    }

    /**
     * Converts EasyMocap's `opt_exp` YAML field into an ordered key -> value map.
     * Supports both the standard EasyMocap list-of-pairs format
     * (`[key1, val1, key2, val2]`) and map format (`{key1: val1}`).
     */
    private fun parseOptExp(raw: Any?): Map<String, String> = when (raw) {
        null -> emptyMap()
        is List<*> -> {
            val result = linkedMapOf<String, String>()
            var i = 0
            while (i + 1 < raw.size) {
                val key = raw[i]?.toString()
                val value = raw[i + 1]?.toString()
                if (!key.isNullOrBlank() && value != null) {
                    result[key] = value
                }
                i += 2
            }
            result
        }
        is Map<*, *> -> {
            val result = linkedMapOf<String, String>()
            for ((k, v) in raw) {
                if (k != null && v != null) {
                    result[k.toString()] = v.toString()
                }
            }
            result
        }
        else -> emptyMap()
    }
}
