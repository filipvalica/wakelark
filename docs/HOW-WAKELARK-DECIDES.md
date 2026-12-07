# How Wakelark decides

Most of what Wakelark does is a setting you can see. This page lists the rest: the fixed rules that change what you hear or what gets sent, with their numbers. If a behaviour surprises you and it is not a setting, it should be here. A unit test (`HowWakelarkDecidesTest`) reads the constants table below and checks every value against the code, so those numbers cannot drift from the app. The test checks the constants table only, not the prose rules around it.

Values are in the unit the code uses (milliseconds, words, counts), and the last column says where to find the constant.

## Rules in plain words

### Replies and phone commands

- Every `[[do: ...]]` tag in a reply runs, in order, each after the one before has said its result (repeats dropped, at most the queue limit below). The first starts when the reply ends, or once the collect window below has passed since the first tag. Text after the tags is not spoken. A new request from you, a cancel, a call, an error ending or voice mode off drops the ones still waiting.
- A few words of lead-in before a command (up to the lead-in limit below) are never spoken, so you hear the result and not "Sure, let me do that" first.
- `[[do: refresh phone state]]` is not a command. It only sends the phone state again.
- A reply to a command the assistant started cannot start another command. It is dropped and logged.
- Every command ends with exactly one result line in the log and one spoken result.
- Three failed turns in a row end the session with the error tone.
- One spoken utterance is capped at 60 seconds.
- A command whose switch is off under Phone commands is not caught on the phone, but it still runs when the assistant asks the phone to run it. Calibrate, open settings, over over, cancel and I'm done have no switch and always work.

### Listening and patience

- Patience (Quick, Normal, Relaxed) decides when you are done talking. It sets five things together: the pause that ends your turn (1.2, 2.5 or 3.5 s; Normal was 1.8 s until v61), how long a finished short command waits before it runs (700, 900 or 1200 ms), the extra wait when a sentence trails off on a word like "and" (1.5, 2.5 or 3.5 s), how long it waits for you to start talking (10, 15 or 25 s) and how short a phrase can be before it is held as a possible fragment (3, 4 or 5 words). Hand-moved sliders read as Custom and keep the Normal values for the short-command wait and the fragment rule. If it cuts you off, raise "Pause that ends your turn" or choose Relaxed.
- After a reply, with "Keep listening after replies" on, the mic stays open for "Keep listening for" (8 s); with it off, the conversation ends unless the reply ends in a question mark, which keeps the mic open for "Time to start talking" for one answer. Questions such as "Read it?" or "Answer?" wait at most 8 seconds either way.
- A paused or interrupted reply is kept for "Keep a paused reply for" (15 minutes by default, 5 to 60); "resume" after that goes to the assistant as a new question.
- A phrase that ends on a connector such as "and", "but" or "so" is held for more of the sentence, up to the hanging limit below.
- "Over over" sends what you said at once.
- A network error with nothing heard restarts listening after 1 second, then after 3 seconds using on-device recognition, and gives up after 10 seconds with one plain line.
- Recognition and speech use the phone's language. If the phone reports none, or has no voice for it, they use English (en-US). There is no setting.
- The recognizer is nudged toward the assistant's name and the wake phrase from Settings, plus any words in your own "Words it mishears" list. Nothing else is built in.

### Ending a conversation

- One list of phrases ends a conversation, in any follow-up window and as a whole command at any time (listed below). "Cancel" and "cancel that" also end it as commands.
- Silence ends it with the normal end tone.

### Microphones, the headset link and recognizer errors

- Auto uses the connected device's own mic. If that mic stays silent (nothing above -72 dBFS) for 5 seconds after its link is held, the phone mic is used for the rest of that connection: the log says `MicGuard device mic silent -> phone mic`, the header reads "Device mic silent", and the device's row on the Devices page says "device mic was silent". The device mic is tried again the next time the device connects.
- The wake recorder does not open on a Bluetooth call link before the link is up. It starts on the phone mic and moves to the headset's mic when the link connects. Wake listening between conversations uses the mic the device's calibration or your choice picks, without switching: when that is the device's own mic, the call link is kept up while the app is armed. It is let go while music plays (holding the mic would turn the music into call quality), during a call, with voice mode off, or when the device mic is silent; while music plays the phone mic listens, and the link is taken back when the music stops. A device that drops the idle link within 10 seconds (some car systems only allow it during a call) is not asked again until it reconnects: idle wake uses the phone mic for it, and conversations still use its mic.
- The link is not kept when music is playing, during a call, or with voice mode off.
- For 30 seconds after a route change or reconnect (earbuds in or out, the call link coming back), the pause that ends your sentence is 1.2 seconds longer, and a result that looks finished still waits 1 second: if you carry on in that second, it is the same utterance.
- A recognizer error (client error, busy, disconnected, audio) is retried after 1 second, then after 5 seconds, before the conversation gives up. A "no speech" error within 3 seconds of the phone's own action, such as opening a setting, is a re-listen (twice at most), not an end.
- Opening a setting, or saying a setting was not found, does not end the listening window: the mic reopens for the next request.
- While the assistant is still working, the spoken filler cycles through six short phrases, never the same one twice in a row. It follows the Cues setting: only Spoken says it.
- A screenshot with the screen off wakes the screen first and waits for it to draw. If the phone is locked it says so and takes no picture.

### Messages

- A message from an app you switched off under Read messages aloud is neither announced nor shared with the assistant, in either sharing mode. It still appears in the app list so you can switch it back on.
- A message is treated as your own echo only when its sender is you: the notification's own user, or exactly "You" or "Me". A message with no sender name is kept.
- A message stamped more than 60 minutes ago is skipped as a re-post. The same words sent twice at different times are two messages.
- Up to 10 messages wait to be announced. A message over 40 words asks "Read it, or just the gist?". The gist is the first sentence, at most 25 words, and even a full read stops at 250 words.
- A message that arrives while you are talking waits until you finish. During a phone call nothing is read out.
- "When I ask" keeps messages on the phone for 24 hours and sends at most 10 with a question about them.
- A message already announced or read is never announced again. "No", "stop", "not now", "skip" or "cancel" during an announcement stops it at once.
- "Mute messages for 30 minutes" (or hours, up to 24 hours) holds announcements; they stay unread for "read my texts". "Unmute messages" ends it. The header shows the end time.

### Pictures

- "Save pictures sent to the assistant" decides whether a copy of a picture that goes to the assistant is kept in the gallery: voice looks, one-shot looks, burst looks, zoom shots and screenshots. When it is off, nothing is written to the gallery for them. "Take a photo", which sends nothing, always saves.
- Pictures you attach by hand: up to 3 per message. A look taken while panning: up to 4.
- Each picture is scaled to at most 2576 pixels on the long side and 4784 visual tokens before it is sent.
- Camera mode closes after 5 minutes without speech. An answer stays frozen on its frame for 10 seconds.
- A look while panning says "Pan slowly" (Cues on Spoken), plays a start tone, captures for about 4 seconds, then plays a done tone. A frame is kept only when it shows another view: after lining the two pictures up, more than half differs, or the view moved a quarter of the frame. Holding still gives one picture.

### Phone state and location

- The phone sends the assistant only the apps listed under "Apps the assistant can open", plus its settings with their values as Settings shows them. Secrets such as the token and the server address are never sent.
- Location follows the "Location for the assistant" mode. In Send and Ask modes, once location is allowed, the phone refreshes one fix about once a minute while it is listening, and a fix older than two minutes is not sent.

- Setting names are matched by close spelling when the exact words find nothing, so a misheard name still opens the right setting. One clear match opens it; two close matches are asked about ("Did you mean A or B?"). The words "settings" and "preferences" are ignored. A request about a setting is never turned into navigation.
- "Nearest <place>" always works on the phone: with no way to look places up, the assistant sends a command and the phone opens the search in Maps ("Showing gas stations near you in Maps"), around the phone, a zip code or a city when one was named.
- The map picker for a fixed place opens on the saved place, else the current fix, else the middle of the map. A fixed place of 0,0 is not accepted.
- Weather is looked up by the server before the assistant answers: a spoken place (any US zip code, a city, "City, State") first, else the fixed place (answered as "At your home, <name>"), else the phone's fix.

### Timers, reminders and alarms

- Timers run up to 24 hours. A reminder more than 8 days out, or an alarm more than 72 hours out, goes to the assistant instead.
- Alarms set by voice are Wakelark's own and are never handed to the Clock app. Voice lists and deletes only those; an alarm named by time that Wakelark does not hold is answered "not one of Wakelark's alarms" and counts as a failed result.
- A ringing alarm plays from the app on the alarm sound with vibration and shows a ringing screen and a notification with Snooze and Stop. It rings until one is used, or for "Stop ringing after" (10 minutes by default, 1 to 30). Snooze waits "Snooze length" (10 minutes by default, 1 to 30). An alarm is not spoken into earbuds.
- A finished timer is spoken, repeated twice more at 45 second intervals, and in a phone call it rings as an ordinary alarm notification instead.
- With "Reminder delivery" on "On this phone", the phone keeps and speaks reminders and timers, on its speaker when no earbuds are connected, even with no connection. "Through the server" only moves reminders to the server; timers stay on the phone either way.

### Server

- With the optional confirmation gate on, reading, looking things up and writing scratch files under temp/ or /tmp never ask; changing or removing existing content and outward actions still need a spoken yes.
- A new request for a conversation stops the turn still running for it.
- A session idle for 20 minutes has its process stopped to free memory; the next request resumes the same conversation from its transcript. When the previous conversation is unknown or was purged, the reply starts a new one.

## Phrases that end a conversation

One list, used by "keep listening" windows and by the media command parser. A leading "ok", "thanks" or "but" and a trailing "please" or "thanks" are ignored; apostrophes are optional.

- `that's all`
- `that is all`
- `that's it`
- `that is it`
- `that'll be all`
- `that will be all`
- `that's all for now`
- `that's it for now`
- `thanks that's all`
- `thank you that's all`
- `stop listening`
- `stop the conversation`
- `end the conversation`
- `go to sleep`
- `we're done`
- `i'm done`
- `i am done`
- `all done`
- `nothing else`
- `never mind`
- `nevermind`
- `forget it`
- `goodbye`
- `good bye`

These also end a text or call flow in progress, where they act as "cancel": `i'm done`, `i am done`, `forget it`, `goodbye`, `good bye`.

## Constants

Each row is checked by the test. Change a value in the code and the test fails until this table matches.

### Listening and endings

| Constant | Value | Unit and meaning | File |
| --- | --- | --- | --- |
| VoiceService.DIRECTIVE_COLLECT_MS | 700 | ms. After a reply's first phone command, how long the rest of the reply may take to bring more. | app/src/main/java/app/wakelark/service/VoiceService.kt |
| DirectiveQueue.MAX | 5 | count. The most phone commands run from one reply. | app/src/main/java/app/wakelark/service/DirectiveQueue.kt |
| EndpointPolicy.SHORT_GRACE_MS | 900 | ms. How long a finished quick command waits before it runs (Patience sets it: 700, 900, 1200). | app/src/main/java/app/wakelark/stt/EndpointPolicy.kt |
| EndpointPolicy.ANSWER_WORDS | 6 | words. From this many words, speech counts as an answer in progress, so a pause gets the longer allowance. | app/src/main/java/app/wakelark/stt/EndpointPolicy.kt |
| EndpointPolicy.ANSWER_SPEECH_MS | 3000 | ms. Or after this much talking, whatever the word count. | app/src/main/java/app/wakelark/stt/EndpointPolicy.kt |
| EndpointPolicy.DEFAULT_ANSWER_PAUSE_MS | 2500 | ms. The pause that ends your turn when Patience is Normal (1800 until v61). | app/src/main/java/app/wakelark/stt/EndpointPolicy.kt |
| UtteranceHeuristics.MIN_COMPLETE_WORDS | 4 | words. Fewer than this is held as a possible fragment (Patience sets it: 3, 4, 5). | app/src/main/java/app/wakelark/stt/UtteranceHeuristics.kt |
| UtteranceHeuristics.UNFINISHED_WAIT_MS | 2500 | ms. Extra listening after words that look unfinished (the Patience send delay). | app/src/main/java/app/wakelark/stt/UtteranceHeuristics.kt |
| UtteranceHeuristics.LONG_TURN_WORDS | 15 | words. From here a complete-looking turn still gets a short extra wait, because in a long turn a pause is usually thinking. | app/src/main/java/app/wakelark/stt/UtteranceHeuristics.kt |
| UtteranceHeuristics.LONG_TURN_WAIT_MS | 1500 | ms. That short extra wait. | app/src/main/java/app/wakelark/stt/UtteranceHeuristics.kt |
| UtteranceHeuristics.MAX_CONTINUATIONS | 3 | count. Extra listening windows in a row for a long turn. | app/src/main/java/app/wakelark/stt/UtteranceHeuristics.kt |
| UtteranceHeuristics.MAX_HANGING_CONTINUATIONS | 8 | count. The same when the last word is a connector such as "and" or "but". | app/src/main/java/app/wakelark/stt/UtteranceHeuristics.kt |
| AndroidSttEngine.SESSION_HARD_TIMEOUT_MS | 60000 | ms. One recognizer session never runs longer than this, so one utterance is capped at 60 seconds. | app/src/main/java/app/wakelark/stt/AndroidSttEngine.kt |
| SttRetryPolicy.FIRST_RETRY_MS | 1000 | ms. After a network error with nothing heard, listening restarts after this. | app/src/main/java/app/wakelark/stt/SttRetryPolicy.kt |
| SttRetryPolicy.SECOND_RETRY_MS | 3000 | ms. The second restart, using on-device recognition. | app/src/main/java/app/wakelark/stt/SttRetryPolicy.kt |
| SttRetryPolicy.GIVE_UP_AFTER_MS | 10000 | ms. After this long in all, one plain error line and back to the wake word. | app/src/main/java/app/wakelark/stt/SttRetryPolicy.kt |
| ErrorStreak.LIMIT | 3 | count. Failed turns in a row that end the session with the error tone. | app/src/main/java/app/wakelark/service/SessionGuards.kt |
| StuckListen.AFTER_MS | 20000 | ms. An open conversation doing nothing re-arms itself after this. | app/src/main/java/app/wakelark/service/SessionGuards.kt |
| FollowUpExtension.EXTEND_MS | 2500 | ms. When speech starts just before the follow-up window closes, the window gets this much more, once. | app/src/main/java/app/wakelark/service/SessionGuards.kt |
| FollowUpExtension.RECENT_SPEECH_MS | 1500 | ms. Speech that began this recently counts as just started. | app/src/main/java/app/wakelark/service/SessionGuards.kt |
| LeadInGate.MAX_WORDS | 3 | words. A lead-in of up to this many words before a phone command in a reply is never spoken. | app/src/main/java/app/wakelark/service/LeadInGate.kt |
| LeadInGate.HOLD_MS | 500 | ms. How long such a lead-in is held back while the command arrives. | app/src/main/java/app/wakelark/service/LeadInGate.kt |
| TalkOverConfirm.WINDOW_MS | 1200 | ms. After a talk-over, the reply resumes if no words arrive within this window. | app/src/main/java/app/wakelark/service/TalkOverConfirm.kt |
| TalkOverConfirm.MAX_WAIT_MS | 2000 | ms. If speech has begun but no words yet, the wait extends once, never past this from the trigger. | app/src/main/java/app/wakelark/service/TalkOverConfirm.kt |
| SlowReplyCue.STILL_WORKING_MS | 6000 | ms. A slow reply says it is still working once, after this long. | app/src/main/java/app/wakelark/service/SlowReplyCue.kt |
| ReplySeek.DEFAULT_SECONDS | 30 | seconds. A plain "go back" or "skip" moves this far, the same as the player. | app/src/main/java/app/wakelark/service/ReplySeek.kt |
| ReplySeek.REPEAT_SECONDS | 10 | seconds. "Repeat that" means about this much: the last sentence or two. | app/src/main/java/app/wakelark/service/ReplySeek.kt |
| KeepListening.DEFAULT_SECONDS | 8 | seconds. Keep listening after replies, default window. | app/src/main/java/app/wakelark/service/KeepListening.kt |
| KeepListening.MAX_SECONDS | 20 | seconds. The longest that window can be set. | app/src/main/java/app/wakelark/service/KeepListening.kt |

### Microphones and the headset link

| Constant | Value | Unit and meaning | File |
| --- | --- | --- | --- |
| MicGuard.SILENT_MS | 5000 | ms. A device mic that stays at the silence floor this long after its link is held is treated as dead for this connection. | app/src/main/java/app/wakelark/audio/MicGuard.kt |
| LinkHold.LINGER_MS | 60000 | ms. A timed hold after a conversation, kept for a device whose mic is not wanted while idle (not used by default: the link is held while armed). | app/src/main/java/app/wakelark/audio/LinkHold.kt |
| LinkHold.QUICK_DROP_MS | 10000 | ms. A device that drops the idle link this soon after it was taken is not asked again until it reconnects. | app/src/main/java/app/wakelark/audio/LinkHold.kt |
| RouteSettle.SETTLE_MS | 30000 | ms. After a route change or reconnect the turn is judged more slowly for this long. | app/src/main/java/app/wakelark/audio/RouteSettle.kt |
| RouteSettle.EXTRA_GRACE_MS | 1200 | ms. Added to the pause that ends your sentence during that time. | app/src/main/java/app/wakelark/audio/RouteSettle.kt |
| RouteSettle.RESUME_JOIN_MS | 1000 | ms. A finished-looking result waits this long for you to carry on, and what you add joins the same utterance. | app/src/main/java/app/wakelark/audio/RouteSettle.kt |
| RecognizerRetry.FIRST_RETRY_MS | 1000 | ms. A recognizer client error is retried after this. | app/src/main/java/app/wakelark/stt/RecognizerRetry.kt |
| RecognizerRetry.SECOND_RETRY_MS | 5000 | ms. The second retry, before the conversation gives up. | app/src/main/java/app/wakelark/stt/RecognizerRetry.kt |
| RecognizerRetry.OWN_ACTION_WINDOW_MS | 3000 | ms. A "no speech" error this soon after the phone's own action is a re-listen. | app/src/main/java/app/wakelark/stt/RecognizerRetry.kt |
| RecognizerRetry.MAX_RELISTENS | 2 | count. Re-listens after the phone's own action, at most. | app/src/main/java/app/wakelark/stt/RecognizerRetry.kt |
| ScreenWakePlan.FIRST_FRAME_WAIT_MS | 900 | ms. After waking a dark screen for a screenshot, the capture waits this long for the first frame. | app/src/main/java/app/wakelark/screenshot/ScreenWake.kt |

### Messages and calls

| Constant | Value | Unit and meaning | File |
| --- | --- | --- | --- |
| MessageListener.STALE_MS | 3600000 | ms. A message stamped older than this (60 minutes) is skipped as a re-post. | app/src/main/java/app/wakelark/texts/MessageListener.kt |
| TextReplyFlow.MAX_QUEUE | 10 | count. Messages waiting to be announced, and recent ones kept for replies; past this the oldest is dropped. | app/src/main/java/app/wakelark/texts/TextReplyFlow.kt |
| TextReplyFlow.MAX_SPOKEN_WORDS | 40 | words. A message up to this long is read as it is; a longer one asks "Read it, or just the gist?". | app/src/main/java/app/wakelark/texts/TextReplyFlow.kt |
| TextReplyFlow.GIST_WORDS | 25 | words. The gist is the first sentence, at most this many words. | app/src/main/java/app/wakelark/texts/TextReplyFlow.kt |
| TextReplyFlow.FULL_READ_WORDS | 250 | words. Even a message read in full stops here. | app/src/main/java/app/wakelark/texts/TextReplyFlow.kt |
| TextReplyFlow.REPLY_MAX_WORDS | 15 | words. Up to this many words, a sentence at "Reply?" is taken as the reply. | app/src/main/java/app/wakelark/texts/TextReplyFlow.kt |
| TextReplyFlow.SHORT_ANSWER_WORDS | 4 | words. Up to this many words, "no ..." at the offer is a decline; longer is a sentence for the assistant. | app/src/main/java/app/wakelark/texts/TextReplyFlow.kt |
| VoiceService.TEXT_ANSWER_WINDOW_MS | 8000 | ms. How long the phone waits for an answer to "Read it?" or "Reply?". | app/src/main/java/app/wakelark/service/VoiceService.kt |
| RecentMessages.WINDOW_MS | 86400000 | ms. Messages kept for "When I ask" sharing: 24 hours. | app/src/main/java/app/wakelark/texts/RecentMessages.kt |
| RecentMessages.MAX_KEPT | 100 | count. Messages kept on the phone. | app/src/main/java/app/wakelark/texts/RecentMessages.kt |
| RecentMessages.MAX_ATTACHED | 10 | count. Messages that ride with one question. | app/src/main/java/app/wakelark/texts/RecentMessages.kt |
| MessageSpeech.MAX_QUOTED_WORDS | 8 | words. How much of a message is quoted back in a read-back. | app/src/main/java/app/wakelark/texts/MessageSpeech.kt |
| InboxReport.MAX_TEXT | 2000 | characters. The most of one message sent to the server in Always share. | app/src/main/java/app/wakelark/texts/InboxReport.kt |
| Dialer.CACHE_MS | 300000 | ms. The phone's contacts are read again after this long. | app/src/main/java/app/wakelark/calls/Dialer.kt |
| CallFlow.MAX_OPTIONS | 3 | count. "Which one?" offers at most this many contacts, starred first. | app/src/main/java/app/wakelark/calls/CallFlow.kt |
| TextReplyFlow.MAX_ANNOUNCED | 200 | messages. How many announced messages are remembered so none is announced twice. | app/src/main/java/app/wakelark/texts/TextReplyFlow.kt |

### Timers, reminders and alarms

| Constant | Value | Unit and meaning | File |
| --- | --- | --- | --- |
| TimerCommand.MAX_MS | 86400000 | ms. The longest timer: 24 hours. | app/src/main/java/app/wakelark/timers/TimerCommand.kt |
| StopwatchCommand.MAX_MS | 86400000 | ms. A stopwatch left running stops itself after a day. | app/src/main/java/app/wakelark/timers/StopwatchCommand.kt |
| ReminderCommand.MAX_DAYS | 8 | days. A reminder further out than this goes to the assistant. | app/src/main/java/app/wakelark/timers/ReminderCommand.kt |
| AlarmCommand.MAX_HOURS | 72 | hours. An alarm further out than this goes to the assistant. | app/src/main/java/app/wakelark/alarms/AlarmCommand.kt |
| TimerVoice.TIMER_REPEAT_MS | 45000 | ms. An unanswered timer is said again after this long. | app/src/main/java/app/wakelark/timers/TimerVoice.kt |
| TimerVoice.TIMER_REPEATS | 2 | count. How many more times it is said. | app/src/main/java/app/wakelark/timers/TimerVoice.kt |

### Camera and pictures

| Constant | Value | Unit and meaning | File |
| --- | --- | --- | --- |
| PendingAttachments.MAX_PHOTOS | 3 | count. Pictures picked or shared by hand that go with the next message. | app/src/main/java/app/wakelark/util/PendingAttachments.kt |
| PendingAttachments.MAX_BURST | 4 | count. Frames in one look taken while panning. | app/src/main/java/app/wakelark/util/PendingAttachments.kt |
| PendingAttachments.MAX_LONG_SIDE | 2576 | pixels. Longest side of a picture sent to the assistant. | app/src/main/java/app/wakelark/util/PendingAttachments.kt |
| PendingAttachments.MAX_VISUAL_TOKENS | 4784 | tokens. Most picture detail the assistant reads (one token per 28 by 28 pixels). | app/src/main/java/app/wakelark/util/PendingAttachments.kt |
| LookAnswer.MAX_BOXES | 6 | count. Boxes drawn on one answer. | app/src/main/java/app/wakelark/camera/LookAnswer.kt |
| LookAnswer.UNSURE_BELOW | 0.5 | fraction. Under this confidence a box is dashed with a question mark. | app/src/main/java/app/wakelark/camera/LookAnswer.kt |
| LookAnswer.DETAIL_MAX | 700 | characters. Longest detail shown under an answer. | app/src/main/java/app/wakelark/camera/LookAnswer.kt |
| CameraActivity.FREEZE_MS | 10000 | ms. An answer stays frozen on its frame for this long. | app/src/main/java/app/wakelark/camera/CameraActivity.kt |
| WatchPolicy.IDLE_CLOSE_MS | 300000 | ms. Camera mode closes after this long (5 minutes) without speech. | app/src/main/java/app/wakelark/camera/WatchPolicy.kt |
| ZoomPlan.MAX_AUTO | 8 | ratio. The assistant never zooms by itself past this. | app/src/main/java/app/wakelark/camera/ZoomPlan.kt |
| ZoomPlan.MIN_GAIN | 1.3 | ratio. A zoom that would gain less than this is skipped. | app/src/main/java/app/wakelark/camera/ZoomPlan.kt |
| ZoomRetry.MAX_SHOTS | 3 | count. Zoomed pictures taken when one comes out blurred. | app/src/main/java/app/wakelark/camera/ZoomRetry.kt |
| VoicePhoto.TIMEOUT_MS | 12000 | ms. A voice photo gives up after this. | app/src/main/java/app/wakelark/camera/VoicePhoto.kt |
| PhotoRunner.CAMERA_PHOTO_TIMEOUT_MS | 15000 | ms. A camera mode photo gives up after this. | app/src/main/java/app/wakelark/camera/PhotoRunner.kt |
| BurstCues.GAP_MS | 150 | ms. Pause after the lead cue before the capture window opens. | app/src/main/java/app/wakelark/camera/BurstCues.kt |
| BurstCues.MAX_LEAD_MS | 2500 | ms. Longest lead cue the window waits for. | app/src/main/java/app/wakelark/camera/BurstCues.kt |
| RetryFrame.MAX_AGE_MS | 20000 | ms. A question retried after a blank result reuses the first try's picture if it is this fresh. | app/src/main/java/app/wakelark/camera/RetryFrame.kt |

### Location, state and playback

| Constant | Value | Unit and meaning | File |
| --- | --- | --- | --- |
| LocationHeader.MAX_AGE_MS | 120000 | ms. A fix older than this is not sent. | app/src/main/java/app/wakelark/location/LocationHeader.kt |
| LocationHeader.REFRESH_MS | 60000 | ms. The background fix is refreshed this often while Send or Ask mode is on and the assistant is listening. | app/src/main/java/app/wakelark/location/LocationHeader.kt |
| LocationAsk.LAPSE_MS | 45000 | ms. The "ask first" location question lapses after this. | app/src/main/java/app/wakelark/location/LocationAsk.kt |
| ParkingManager.FIX_TIMEOUT_MS | 20000 | ms. Saving a parking spot waits this long for a fix. | app/src/main/java/app/wakelark/parking/ParkingManager.kt |
| PhoneState.MAX_BYTES | 60000 | bytes. The phone state document is cut down to this size, apps first. | app/src/main/java/app/wakelark/state/PhoneState.kt |
| PhoneState.MAX_SETTINGS | 200 | count. Settings listed in the phone state. | app/src/main/java/app/wakelark/state/PhoneState.kt |
| PhoneStateSync.APPS_TTL_MS | 600000 | ms. The installed app list is re-read at most this often. | app/src/main/java/app/wakelark/state/PhoneStateSync.kt |
| PlayVerify.SEND_PLAY_AT_MS | 3000 | ms. If music is not playing by now, the phone sends play. | app/src/main/java/app/wakelark/play/PlayVerify.kt |
| PlayVerify.GIVE_UP_AT_MS | 6500 | ms. Then it says the app did not start playing. | app/src/main/java/app/wakelark/play/PlayVerify.kt |
| AppCommands.ANSWER_WINDOW_MS | 30000 | ms. How long "which app?" waits for an answer. | app/src/main/java/app/wakelark/play/AppCommands.kt |

### Server

| Constant | Value | Unit and meaning | File |
| --- | --- | --- | --- |
| WAKELARK_IDLE_REAP_MINUTES (idle_reap_minutes) | 20 | minutes. A session idle this long has its process stopped; the next request resumes it. | server/wakelark_bridge/config.py |
| INBOX_MAX | 10 | count. Messages added to one request as the messages note. | server/wakelark_bridge/inbox.py |

