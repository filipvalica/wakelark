package app.wakelark.api

/**
 * The response id a stream announced at `response.created`, kept until the stream finishes or is
 * cut. A stream the app cancels on purpose (a [[do: ...]] already ran) used to drop its id, so
 * that turn was missing from the previous_response_id chain.
 */
class ResponseIdKeeper {
    private var created: String? = null

    @Synchronized fun reset() { created = null }

    @Synchronized fun created(id: String?) { created = id?.trim()?.takeIf { it.isNotEmpty() } }

    /** The stream finished normally; its own completion path persists the id. */
    @Synchronized fun completed() { created = null }

    /** The stream was cut: the id to persist once, or null when there is none or it was already handed over. */
    @Synchronized fun takeOnCancel(): String? = created.also { created = null }
}
