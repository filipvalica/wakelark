package app.wakelark.play

import org.junit.Assert.assertEquals
import org.junit.Test

class ChoiceAnswerTest {
    private val two = listOf("Spotify", "YouTube Music")
    private fun r(s: String, o: List<String> = two) = ChoiceAnswer.parse(s, o)

    @Test
    fun picks() {
        val table = listOf(
            "spotify" to 0, "Spotify please" to 0, "youtube music" to 1, "the youtube one" to 1, "first" to 0, "the first one" to 0, "the second one" to 1,
            "second" to 1, "the other one" to 1, "two" to 1, "one" to 0, "use spotify" to 0, "play it on spotify" to 0,
        )
        for ((said, i) in table) assertEquals(said, ChoiceAnswer.Result.Pick(i), r(said))
    }

    @Test
    fun neither() {
        for (s in listOf("neither", "no", "cancel", "never mind", "none of them", "forget it")) assertEquals(s, ChoiceAnswer.Result.Neither, r(s))
    }

    @Test
    fun anythingElseIsANewRequest() {
        for (s in listOf("what's the weather", "navigate to the hardware store", "set a timer for 5 minutes", "", "pandora", "play something else entirely please now"))
            assertEquals(s, ChoiceAnswer.Result.NotAnAnswer, r(s))
    }

    @Test
    fun thirdOnlyWithThreeOptions() {
        val three = listOf("A App", "B App", "C App")
        assertEquals(ChoiceAnswer.Result.Pick(2), r("the third one", three))
        assertEquals(ChoiceAnswer.Result.NotAnAnswer, r("the third one", two))
    }

    @Test
    fun theQuestion() {
        assertEquals("Which app, Spotify or YouTube Music?", ChoiceAnswer.question(two))
        assertEquals("Which app, A, B or C?", ChoiceAnswer.question(listOf("A", "B", "C")))
    }

    @Test
    fun yesAnswersAOneOptionQuestionOnly() {
        val one = listOf("Audible")
        for (y in listOf("yes", "yeah", "yep please", "sure", "that one", "okay")) assertEquals(y, ChoiceAnswer.Result.Pick(0), r(y, one))
        assertEquals(ChoiceAnswer.Result.Neither, r("no", one))
        assertEquals(ChoiceAnswer.Result.Pick(0), r("audible", one))
        assertEquals(ChoiceAnswer.Result.NotAnAnswer, r("what time is it", one))
        assertEquals("yes does not pick between two", ChoiceAnswer.Result.NotAnAnswer, r("yes"))
    }
}
