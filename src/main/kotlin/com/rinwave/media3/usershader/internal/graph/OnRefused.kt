package com.rinwave.media3.usershader.internal.graph

/** Gets the pass that prevents an optimization, if it is a single one, and the reason. */
internal typealias OnRefused = (pass: PlannedPass?, reason: String) -> Unit
