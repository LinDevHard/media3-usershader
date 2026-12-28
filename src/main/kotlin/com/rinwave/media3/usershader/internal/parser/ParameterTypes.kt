package com.rinwave.media3.usershader.internal.parser

import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderParam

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
