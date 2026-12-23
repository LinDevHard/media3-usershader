package com.rinwave.media3.usershader

/** Retains the JVM entry point used by clients compiled against 0.1.x. */
@Deprecated(
    message = "Use UserShaderParser instead.",
    replaceWith = ReplaceWith("UserShaderParser", "com.rinwave.media3.usershader.UserShaderParser"),
)
public object MpvUserShaderParser {
    internal const val HOOKED: String = UserShaderParser.HOOKED

    public fun parse(source: String): ShaderDocument = UserShaderParser.parse(source)
}
