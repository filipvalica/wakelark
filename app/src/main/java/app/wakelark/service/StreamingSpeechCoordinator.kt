package app.wakelark.service

/** Coordinates streaming speech: emits sentences via SentenceSplitter as they complete. */
class StreamingSpeechCoordinator {
    private var splitter = SentenceSplitter()
    private var lastEmittedSentence: String? = null

    fun onChunk(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        return splitter.feed(text)
    }

    fun onDone(fullText: String? = null): List<String> {
        val sentences: List<String> = if (fullText != null) {
            // Feed fullText into the splitter so any text that arrived via Done
            // but wasn't captured in individual Chunk events is properly split.
            val newSplitter = SentenceSplitter()
            newSplitter.feed(fullText)
            newSplitter.flush()
        } else {
            splitter.flush()
        }
        // Deduplicate against already-emitted sentences
        return sentences.filter { it != lastEmittedSentence }.also {
            sentences.lastOrNull()?.let { lastEmittedSentence = it }
        }
    }

    fun reset() {
        splitter = SentenceSplitter()
        lastEmittedSentence = null
    }
}
