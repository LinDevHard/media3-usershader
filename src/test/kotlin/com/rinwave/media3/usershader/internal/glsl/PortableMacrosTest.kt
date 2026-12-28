package com.rinwave.media3.usershader.internal.glsl

import com.rinwave.media3.usershader.UserShaderParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Adreno rejects macro names as macro arguments and some comments inside `#define`. */
class PortableMacrosTest {

    /** The generated shader without its `#define` lines. */
    private fun code(body: String): String {
        val document = UserShaderParser.parse("//!HOOK MAIN\n//!BIND HOOKED\n$body")
        return ShaderPreamble.fragmentShader(document.passes.single(), document = document)
            .replace("\\\n", " ").lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
    }

    private fun hook(defines: String, code: String) = code("$defines\nvec4 hook() { float r = 0.0; $code return vec4(r); }")
        .substringAfter("float r = 0.0; ").substringBefore(" return").replace(Regex("\\s+"), " ")

    @Test fun nestedCallsAreExpanded() = assertEquals(
        "add(0) add(0+1) add(0+2) add(0+2+1)",
        hook("#define add(i) r += float(i);\n#define I2(f, n) f(n) f(n+1)\n#define I4(f, n) I2(f, n) \\\n  I2(f, n+2)", "I4(add, 0)"),
    )

    @Test fun nestedParenthesesStayInOneArgument() = assertEquals(
        "add(max(1, 2));",
        hook("#define add(i) r += float(i)\n#define CALL(f, n) f(n) // note", "CALL(add, max(1, 2));"),
    )

    @Test fun callsInsideOtherMacrosAreExpanded() {
        val document = UserShaderParser.parse(
            "//!HOOK MAIN\n//!BIND HOOKED\n#define add(i) r += float(i);\n#define I(f, n) f(n)\n#define ALL I(add, 7)\n" +
                "vec4 hook() { float r = 0.0; ALL return vec4(r); }",
        )
        assertTrue("#define ALL add(7)" in ShaderPreamble.fragmentShader(document.passes.single(), document = document))
    }

    @Test fun conditionalDefinitionsAreLeftToTheDriver() = assertEquals(
        "I(add, 0)",
        hook("#define add(i) r += float(i);\n#if 1\n#define I(f, n) f(n)\n#else\n#define I(f, n) f(n+1)\n#endif", "I(add, 0)"),
    )

    @Test fun ordinaryMacrosAreUntouched() =
        assertEquals("r = SQ(2.0);", hook("#define SQ(x) ((x) * (x))", "r = SQ(2.0);"))

    @Test fun definitionsLoseTheirComments() {
        val document = UserShaderParser.parse(
            "//!HOOK MAIN\n//!BIND HOOKED\n#define A(x) (x /* + (x) */)  // note\n#define B 1\nvec4 hook() { return vec4(A(B)); } // kept",
        )
        val shader = ShaderPreamble.fragmentShader(document.passes.single(), document = document)
        assertTrue("#define A(x) (x  )\n#define B 1\n" in shader)
        assertTrue("// kept" in shader)
    }

    @Test fun krigBilateralHasNoMacroNamesAsArguments() {
        val source = javaClass.getResourceAsStream("/usershader/KrigBilateral.glsl")!!.bufferedReader().use { it.readText() }
        val document = UserShaderParser.parse(source)
        val shader = ShaderPreamble.fragmentShader(document.passes.last(), document = document)
        assertFalse(Regex("""\(getnsum\b""").containsMatchIn(shader))
        assertEquals(9, Regex("""^\s*getnsum.*$""", RegexOption.MULTILINE).find(shader)!!.value.split("getnsum(").size - 1)
    }
}
