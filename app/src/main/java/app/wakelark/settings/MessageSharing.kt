package app.wakelark.settings

/**
 * Settings, "Share incoming messages with the assistant": where message content may go.
 * Pure Kotlin so the migration from the v39 switch is tested.
 *
 * Why three ways (approved 2026-10-29): the v39 switch was all or nothing. Off kept the
 * assistant blind to texts; on sent every message to the server as it arrived, which is
 * more than someone who only wants "what did Sam say?" answered should have to give up.
 * [ASK] keeps them on the phone and sends the matching ones with that one question.
 */
enum class MessageSharing(val stored: String) {
    /** Nothing about messages leaves the phone. */
    OFF("off"),
    /** Kept on the phone (24 h); sent only with a question about them (texts/LocalInbox). */
    ASK("ask"),
    /** v39 "on": each message and its outcome go to the server at arrival (texts/InboxUploader). */
    ALWAYS("always");

    companion object {
        /**
         * The mode from prefs. [stored] is the v40 key; when it is missing or unreadable, the v39
         * switch decides: on becomes [ALWAYS] (what the user had), off or never set becomes [OFF].
         */
        fun fromStored(stored: String?, legacyShare: Boolean): MessageSharing =
            entries.firstOrNull { it.stored == stored } ?: if (legacyShare) ALWAYS else OFF
    }
}
