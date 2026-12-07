package app.wakelark.camera

/**
 * In camera mode, which words skip the look call and go straight to the assistant.
 *
 * Every utterance used to go with a frame to the look model, which then decided whether the
 * question was about the view and handed the rest over, a frame and about 3 s later. Questions
 * about the app itself ("is there a way to exit camera mode", a feature idea, a reminder) were
 * answered with "I'll pass it to the main assistant". A rule
 * does this better: words about the app, the phone or his day go to the assistant; anything
 * that points at the view stays with the look call, which is also the default. Zoom and focus
 * words stay with the look call too: the look model can zoom, the assistant cannot.
 * The exact zoom commands are claimed earlier still, by CameraModeCommand.
 */
object LookRoute {

    private val NON_VISUAL = Regex(
        "\\b(?:camera mode|the app|this app|settings?|feature|features|test|testing|bug|log it|" +
            "remind(?:er)?s?|timer|calendar|email|text message|texts?|call|meeting|schedule|" +
            "exit|turn off|switch off|how do i|is there a way)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val VISUAL = Regex(
        "\\b(?:see|look(?:ing)? at|what(?:'s| is) (?:this|that|it)|this one|that one|in front|ahead|" +
            "behind|left|right|color|colour|count|how many|read (?:the|that|this|it)|which one|where is)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** True when [text] is about the app or his day, not about what the camera shows. */
    fun toAssistant(text: String): Boolean = NON_VISUAL.containsMatchIn(text) && !VISUAL.containsMatchIn(text)
}
