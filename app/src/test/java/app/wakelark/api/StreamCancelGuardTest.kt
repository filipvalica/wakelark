package app.wakelark.api

import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/**
 * The 2026-10-30 out-of-memory crash: a cancelled stream's CancellationException was swallowed
 * and a reconnect loop with no suspension point then spun until the heap ran out. The client
 * has no JVM harness for OkHttp, so this guards the shape of the code instead.
 */
class StreamCancelGuardTest {
    private val src = File("src/main/java/app/wakelark/api/AssistantApiClient.kt").readText()

    @Test fun cancellationIsNotSwallowed() {
        assertFalse(Regex("""catch\s*\(\s*_\s*:\s*CancellationException\s*\)""").containsMatchIn(src))
    }

    @Test fun noReconnectLoop() {
        assertFalse(src.contains("while (listener._reconnectPending"))
        assertFalse(src.contains("fun reconnectWithBackoff"))
    }
}
