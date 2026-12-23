package com.rinwave.media3.usershader

import java.util.Collections

/** Thread-safe overrides. All passes in one frame see the same snapshot. */
public class DynamicShaderParameters internal constructor(document: ShaderDocument) {
    /** Names available for live changes, excluding graph dependencies and pinned file overrides. */
    public val names: Set<String> = Collections.unmodifiableSet(document.dynamicNames)
    @Volatile internal var snapshot: Map<String, Float> = emptyMap()
        private set

    /** Change one value for the next rendered frame. Each declaration applies its own bounds. */
    public operator fun set(name: String, value: Float): Unit = update(mapOf(name to value))

    /** Apply a batch atomically. Unknown, fixed and non-finite entries reject the entire batch. */
    @Synchronized
    public fun update(values: Map<String, Float>) {
        val next = snapshot.toMutableMap()
        for ((name, value) in values) {
            require(name in names) { "Unknown or fixed shader parameter: $name" }
            require(value.isFinite()) { "Non-finite shader parameter: $name" }
            next[name] = value
        }
        if (next != snapshot) snapshot = next
    }

    /** Restore constructor overrides or shader defaults. */
    @Synchronized
    public fun reset() {
        snapshot = emptyMap()
    }
}

internal val ShaderParam.scalarType: String
    get() = type.ifEmpty { if (enum) "int" else "float" }

internal fun ShaderDocument.findDynamicNames(): Set<String> {
    val names = mutableSetOf<String>()
    val fixed = mutableSetOf<String>()
    for (pass in passes) {
        for (param in pass.parameters ?: params) {
            val name = param.name
            if (name in pass.parameterValues) continue
            if (!param.dynamic || param.constant || param.define ||
                param.scalarType !in setOf("float", "int", "uint") ||
                pass.width?.references(name) == true || pass.height?.references(name) == true ||
                pass.condition?.references(name) == true
            ) {
                fixed.add(name)
            } else {
                names.add(name)
            }
        }
    }
    return names - fixed
}
