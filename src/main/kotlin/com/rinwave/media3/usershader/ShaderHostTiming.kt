package com.rinwave.media3.usershader

/** Host measurements for a single graph pass, in execution order. Compute call times are wall times. */
public data class ShaderHostTiming(
    public val pass: RuntimeShaderPass,
    public val threadCpu: FrameDurations?,
    public val wall: FrameDurations?,
    public val dispatch: FrameDurations?,
    public val barrier: FrameDurations?,
    public val flush: FrameDurations?,
)
