//!DESC scaler probe
//!HOOK POSTKERNEL
//!BIND HOOKED
//!BIND PREKERNEL
//!WHEN HOOKED.w PREKERNEL.w = !
// Changes nothing, but runs only when the frame was resized before it.
vec4 hook() { return HOOKED_tex(HOOKED_pos); }
