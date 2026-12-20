package vn.uit.healthos.core.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class IncomingSharedImageTest {

    @Test fun extrasAreStrippedAfterIngestionFinishes() = runBlocking {
        val events = mutableListOf<String>()

        val result = IncomingSharedImage.stripAfterIngest(strip = { events += "strip" }) {
            events += "ingest"
            "copied"
        }

        assertEquals("copied", result)
        assertEquals(listOf("ingest", "strip"), events)
    }

    @Test fun extrasAreStrippedWhenIngestionFails() = runBlocking {
        var stripped = 0

        val failure = runCatching {
            IncomingSharedImage.stripAfterIngest(strip = { stripped++ }) { throw IOException("read failed") }
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(1, stripped)
    }

    @Test fun extrasSurviveWhenIngestionIsCancelledMidCopy() = runBlocking {
        var stripped = 0
        val started = CompletableDeferred<Unit>()

        val ingestion = async(Dispatchers.Default) {
            IncomingSharedImage.stripAfterIngest(strip = { stripped++ }) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        ingestion.cancel()

        val failure = runCatching { ingestion.await() }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(0, stripped)
    }
}
