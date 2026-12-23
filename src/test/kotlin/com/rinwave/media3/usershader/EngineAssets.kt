package com.rinwave.media3.usershader

import java.io.File

// Snapshot of Sakuro's shader assets used only for regression tests.
internal fun engineAsset(path: String): File = File("src/test/resources/engine", path)
