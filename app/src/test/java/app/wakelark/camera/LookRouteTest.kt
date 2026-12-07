package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class LookRouteTest {
    @Test
    fun appQuestionsGoToTheAssistantAndViewQuestionsStay() {
        val rows = listOf(
            "is there a way for me to exit camera mode using my voice" to true,
            "remind me at 5 to call the garage" to true,
            "log it as a feature request for the app" to true,
            "what's the next test" to true,
            "what do you see" to false,
            "what can you tell me about the green truck" to false,
            "read the sign ahead" to false,
            "how many cars are in front of me" to false,
            "which one is the bottle" to false,
            "can you read that plate if you zoom" to false,
            "zoom in on the left sign" to false,
            "zoom in so I can read it" to false,
            "focus on the plate" to false,
            "how do I zoom" to true,
            "okay" to false,
        )
        for ((text, want) in rows) assertEquals(text, want, LookRoute.toAssistant(text))
    }
}
