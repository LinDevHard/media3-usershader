package com.rinwave.releasecheck

import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.releasecheck.client.Client
import com.rinwave.releasecheck.client041.Client041
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the clients compiled against published releases on top of the candidate. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class OldClientTest {
    @Test fun runsUnchanged() = Client.run(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun runsUnchangedSince041() = Client041.run(InstrumentationRegistry.getInstrumentation().targetContext)
}
