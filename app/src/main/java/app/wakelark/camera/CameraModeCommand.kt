package app.wakelark.camera

/**
 * Spoken camera-mode commands (docs: CAPABILITIES.md, "Camera mode"):
 *  - [ENTER]: "camera mode", "look with me". Opens the live camera screen.
 *  - [LEAVE]: "stop camera", "close the camera". Only while camera mode is on.
 *  - [LIVE]: "back", "go live". A frozen answer goes back to the live view.
 *  - [LOOK]: "look", "what about now", "this one". An immediate frame, no question needed.
 *  - [WATCH], [WATCH_QUIET]: "watch me work", "watch quietly". Opens camera mode if needed and starts
 *    watch mode (phone on a tripod: a frame goes out when the scene changes, and the assistant speaks
 *    only when it has something worth saying; quiet raises the bar to safety and mismatches).
 *  - [UNWATCH]: "stop watching". Watch mode ends, camera mode stays.
 *  - [ZOOM_IN], [ZOOM_IN_MORE], [ZOOM_MAX], [ZOOM_RESET]: "zoom in", "zoom in more", "zoom all the way in",
 *    "zoom out" (a reset to 1x). Only while camera mode is open. The assistant also zooms by itself (ZoomPlan).
 *
 * 2026-10-28 20:29-20:33: three shelf photos sent by hand, one by one, to compare products at
 * a store, and the label was too small to read. Camera mode keeps the camera up and sends a
 * frame every time the user speaks. Every pattern matches the whole utterance, so a sentence
 * that only mentions the camera ("camera mode was slow") still goes to the assistant, and the
 * short [LOOK] and [LIVE] words mean nothing outside camera mode. Pure Kotlin for unit tests.
 */
enum class CameraModeCommand {
    ENTER, LEAVE, LIVE, LOOK, WATCH, WATCH_QUIET, UNWATCH, ZOOM_IN, ZOOM_IN_MORE, ZOOM_MAX, ZOOM_RESET;

    companion object {
        private const val TAIL = "(?: please| now| isaac| thanks| thank you)*"
        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|can you|could you|would you|please|let's|lets|let us) )*")

        private val ENTER_SAID = Regex(
            "^(?:(?:open|start|turn on|switch to|go to|use|enter|launch|do|try)(?: the)? )?(?:camera mode|live camera|camera view)(?: on)?$TAIL$|" +
                "^(?:take me to|go to|switch to)(?: the)? camera(?: screen| page)?$TAIL$|" +
                "^(?:look|shop|go shopping) with me$TAIL$|" +
                "^(?:open|start|turn on) the camera and look$TAIL$",
        )
        private val WATCH_SAID = Regex(
            "^(?:(?:start|turn on|begin|switch to)(?: the)? )?(?:watch me work(?: on .{3,60})?|watch mode(?: on)?|watch what i'm doing|keep watching)$TAIL$",
        )
        private val WATCH_QUIET_SAID = Regex(
            "^(?:watch (?:me )?(?:work )?quietly|(?:start|turn on) (?:quiet watch(?: mode)?|watch mode quietly)|quiet watch(?: mode)?|watch me work quietly)$TAIL$",
        )
        private val UNWATCH_SAID = Regex(
            "^(?:stop watching(?: me)?|stop (?:the )?watch(?: mode)?|watch mode off|turn off (?:the )?watch(?: mode)?|no more watching|that's enough watching)$TAIL$",
        )
        private val LEAVE_SAID = Regex(
            "^(?:(?:stop|close|exit|leave|end|quit|turn off|switch off|done with|that's enough|enough)(?: the)? (?:camera(?: mode)?|live camera)|" +
                "camera(?: mode)? off|no more camera|put the camera away)$TAIL$",
        )
        private val LIVE_SAID = Regex("^(?:back|go live|live|live view|back to live|back to the camera|unfreeze|show me live)$TAIL$")
        private val LOOK_SAID = Regex(
            "^(?:and )?(?:look|look now|look again|look here|now look|take a look|have a look|look at it|" +
                "(?:what|how) about now|and now|" +
                "(?:what|how) about (?:this|that|these|those)(?: one| ones)?|this one|that one|these ones|those ones|" +
                "(?:this|that) one instead|check (?:this|that)(?: one)?|" +
                "(?:(?:can|do) you )?see (?:it|this|that)(?: now)?|what do you see(?: now)?|what about here)$TAIL$",
        )

        private val ZOOM_MAX_SAID = Regex("^(?:zoom (?:all the way in|in all the way|in as far as (?:it|you) can|to (?:the )?max(?:imum)?|in max(?:imum)?|max(?:imum)?)|(?:max(?:imum)?|full) zoom)$TAIL$")
        private val ZOOM_IN_MORE_SAID = Regex("^(?:zoom in (?:a lot|much more|even more|some more|more|again|further|a lot more)|zoom (?:more|further|again)|more zoom|zoom in a lot)$TAIL$")
        private val ZOOM_IN_SAID = Regex("^(?:zoom in(?: a (?:bit|little))?|zoom closer|zoom in closer|zoom up)$TAIL$")
        private val ZOOM_RESET_SAID = Regex("^(?:zoom (?:all the way )?out(?: all the way| a lot| fully)?|reset (?:the )?zoom|zoom reset|no zoom|zoom off|normal zoom|zoom back(?: out)?|zoom to normal|stop zooming|unzoom)$TAIL$")

        private fun said(utterance: String) = PhotoCommand.norm(utterance).replace(LEAD, "").trim()

        /** [active]: camera mode is on now. While it is off only [ENTER], [WATCH] and [WATCH_QUIET] are recognised (watch opens camera mode itself); everything else returns null. */
        fun parse(utterance: String, active: Boolean): CameraModeCommand? {
            val s = said(utterance)
            if (s.isEmpty()) return null
            if (WATCH_QUIET_SAID.matches(s)) return WATCH_QUIET
            if (WATCH_SAID.matches(s)) return WATCH
            if (ENTER_SAID.matches(s)) return ENTER
            if (!active) return null
            if (UNWATCH_SAID.matches(s)) return UNWATCH
            if (LEAVE_SAID.matches(s)) return LEAVE
            if (LIVE_SAID.matches(s)) return LIVE
            if (ZOOM_MAX_SAID.matches(s)) return ZOOM_MAX
            if (ZOOM_IN_MORE_SAID.matches(s)) return ZOOM_IN_MORE
            if (ZOOM_IN_SAID.matches(s)) return ZOOM_IN
            if (ZOOM_RESET_SAID.matches(s)) return ZOOM_RESET
            if (LOOK_SAID.matches(s)) return LOOK
            return null
        }
    }
}
