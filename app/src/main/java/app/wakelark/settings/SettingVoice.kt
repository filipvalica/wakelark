package app.wakelark.settings

import app.wakelark.timers.TimerCommand

/**
 * Settings by voice (request 2026-11-17): "set sleep timer to 2 hours", "turn off keep listening", "set cue style to
 * spoken", "change the reply window to 15 seconds", "mark the car as not private". The assistant's
 * `[[do: set <setting> to <value>]]` takes the same path. Reply length keeps its own parser (settings/ReplyLength).
 *
 * A setting is found only when every word of one of its names is said (close spellings count), so "set a timer for 5
 * minutes", "turn on the flashlight" and "set the volume to 5" never land here: no setting is called "timer",
 * "flashlight" or "volume" alone, and a phone command switch needs the word "command". Privacy and confirmation
 * settings change only from the user's own words, never from an assistant tag. Values are clamped to the slider's
 * range and snapped to its step, and the reply says when a value was clamped. Pure, no Android.
 */
object SettingVoice {
    enum class AmountUnit { SECONDS, MINUTES, PERCENT, TIMES, NUMBER }

    sealed class Kind {
        object Toggle : Kind()
        data class Amount(val unit: AmountUnit, val min: Double, val max: Double, val step: Double) : Kind()
        data class Choice(val options: List<Option>) : Kind()
    }

    /** [id] is what the apply step stores; [label] is said back; [words] are what may be said for it. */
    data class Option(val id: String, val label: String, val words: List<String>)

    data class Spec(val key: String, val names: List<String>, val kind: Kind, val userOnly: Boolean = false)

    /** What was said, before it is matched to a setting. */
    sealed class Said {
        data class To(val name: String, val value: String) : Said()
        data class Switch(val name: String, val on: Boolean) : Said()
        data class Private(val device: String, val on: Boolean) : Said()
        /** An app on or off one of the app lists: the apps whose messages are read aloud, or the apps the assistant may open. [named]: the list itself was named, so an unknown app is answered rather than passed on. */
        data class AppSwitch(val list: AppList, val app: String, val on: Boolean, val named: Boolean) : Said()
    }

    enum class AppList(val key: String) { READ("read_apps"), OPEN("open_apps") }

    /** A value ready to store: a switch, an amount in the spec's own unit, or an option id. */
    sealed class Value {
        data class On(val on: Boolean) : Value()
        data class Amount(val v: Double, val clamped: Int) : Value()  // clamped: -1 raised to the minimum, 1 lowered to the maximum
        data class Pick(val option: Option) : Value()
    }

    sealed class Outcome {
        data class Set(val spec: Spec, val value: Value) : Outcome()
        data class Say(val line: String) : Outcome()
        object PassOn : Outcome()
    }

    private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|so|hey|please) )*(?:(?:can|could|would|will) you )?(?:please )?")
    private val TRAIL = Regex("(?: (?:please|for me|now|thanks|thank you|from now on))+$")
    private val PRIVATE = Regex("^(?:mark|make|set|switch|turn)(?: the| my)? (.+?) (?:as |to |to be )?(private|not private|public)$")
    private val SWITCH_FIRST = Regex("^(?:turn|switch|set) (on|off) (?:the |my )?(.+)$")
    private val SWITCH_LAST = Regex("^(?:turn|switch|set) (?:the |my )?(.+?) (on|off)$")
    private val ENABLE = Regex("^(enable|disable) (?:the |my )?(.+)$")
    private val SET_TO = Regex("^(?:set|change|put|make|switch|turn)(?: the| my| your)? (.+?) (?:(?:up |down )?to|at|for|on to) (.+)$")

    // The app lists (v67, 2026-11-17 17:50: "remove telegram from choose which apps are read", heard as "red").
    private const val APPS = "(?:the )?(?:list of )?(?:messaging |message )?(?:apps|applications)"
    private const val READ = "(?:read|red|reed)(?: aloud| out loud| out)?"
    private val READ_LIST_OFF = Regex("^(?:remove|take|drop|delete) (.+?) (?:from|off|out of) (?:(?:choose )?(?:which )?$APPS(?: (?:that )?(?:are|get)| to be| i want)? $READ(?: list)?|(?:the )?(?:read|red|reading) (?:apps|list|apps list))$")
    private val READ_LIST_ON = Regex("^(?:add|put) (.+?) (?:back )?(?:to|on|onto|in|into) (?:(?:choose )?(?:which )?$APPS(?: (?:that )?(?:are|get)| to be| i want)? $READ(?: list)?|(?:the )?(?:read|red|reading) (?:apps|list|apps list))$")
    private val READ_STOP = Regex("^(?:stop|don'?t|do not|never) (?:read|red|reading)(?: out| aloud)? (?:my |any |the )?(.+?) (?:messages|texts|chats|notifications)$")
    private val READ_STOP_FROM = Regex("^(?:stop|don'?t|do not|never) (?:read|red|reading)(?: out| aloud)? (?:messages|texts) from (.+)$")
    private val READ_AGAIN = Regex("^(?:start|resume|go back to) (?:reading|reading out) (?:my )?(.+?) (?:messages|texts|chats)(?: again| aloud)?$|^(?:read|red) (?:my )?(.+?) (?:messages|texts|chats) (?:aloud )?again$")
    private const val ME = "(?:isaac|you|the assistant|the app)"
    private val OPEN_ON = Regex("^(?:let|allow) $ME (?:to )?open (.+)$")
    private val OPEN_OFF = Regex("^(?:don'?t|do not|stop|never) (?:let|letting|allow|allowing) $ME (?:to )?open (.+)$")

    private fun appSwitch(s: String): Said.AppSwitch? {
        READ_LIST_OFF.matchEntire(s)?.let { return Said.AppSwitch(AppList.READ, it.groupValues[1], on = false, named = true) }
        READ_LIST_ON.matchEntire(s)?.let { return Said.AppSwitch(AppList.READ, it.groupValues[1], on = true, named = true) }
        READ_STOP.matchEntire(s)?.let { return Said.AppSwitch(AppList.READ, it.groupValues[1], on = false, named = false) }
        READ_STOP_FROM.matchEntire(s)?.let { return Said.AppSwitch(AppList.READ, it.groupValues[1], on = false, named = false) }
        READ_AGAIN.matchEntire(s)?.let { m -> return Said.AppSwitch(AppList.READ, m.groupValues[1].ifEmpty { m.groupValues[2] }, on = true, named = false) }
        OPEN_OFF.matchEntire(s)?.let { return Said.AppSwitch(AppList.OPEN, it.groupValues[1], on = false, named = true) }
        OPEN_ON.matchEntire(s)?.let { return Said.AppSwitch(AppList.OPEN, it.groupValues[1], on = true, named = true) }
        return null
    }

    fun parse(utterance: String): Said? {
        val s = TimerCommand.norm(utterance.replace("%", " percent")).replace(LEAD, "").replace(TRAIL, "").trim()
        if (s.isEmpty() || s.split(' ').size > 14) return null
        appSwitch(s)?.let { return it }
        PRIVATE.matchEntire(s)?.let { return Said.Private(it.groupValues[1], it.groupValues[2] == "private") }
        SWITCH_FIRST.matchEntire(s)?.let { return Said.Switch(it.groupValues[2], it.groupValues[1] == "on") }
        SWITCH_LAST.matchEntire(s)?.let { return Said.Switch(it.groupValues[1], it.groupValues[2] == "on") }
        ENABLE.matchEntire(s)?.let { return Said.Switch(it.groupValues[2], it.groupValues[1] == "enable") }
        SET_TO.matchEntire(s)?.let { m ->
            val v = m.groupValues[2]
            if (v == "on" || v == "off") return Said.Switch(m.groupValues[1], v == "on")
            return Said.To(m.groupValues[1], v)
        }
        return null
    }

    // -- matching a name to a setting --

    private val FILLER = setOf("the", "my", "your", "a", "an", "setting", "settings", "option", "preference", "preferences", "app", "wakelark")

    internal fun tokens(s: String): List<String> = TimerCommand.norm(s).split(' ').filter { it.isNotEmpty() && it !in FILLER }.map { SettingsFuzzy.HOMOPHONES[it] ?: it }

    private val nameTokens = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
    /** [tokens] of a spec name or label, kept: the names do not change while the app runs. */
    private fun nameTokens(name: String): List<String> = nameTokens.getOrPut(name) { tokens(name) }

    private fun covers(name: List<String>, said: List<String>): Boolean =
        name.isNotEmpty() && name.all { n -> said.any { SettingsFuzzy.wordSimilarity(n, it) >= 0.8 } }

    /** Score of [said] for one name: its length, less half a point per word said that is not in it; null if a word of the name is missing. */
    private fun score(name: List<String>, said: List<String>): Double? {
        if (!covers(name, said)) return null
        val extra = said.count { s -> name.none { SettingsFuzzy.wordSimilarity(it, s) >= 0.8 } }
        return if (extra > 1) null else name.size - 0.5 * extra
    }

    /** [phrase] names one of the phone command rows of Settings, Phone commands ("Alarms", "Timers", "Volume"). */
    private fun namesACommand(labels: Map<String, String>, phrase: String): Boolean {
        val said = tokens(phrase)
        return said.isNotEmpty() && labels.any { (k, v) -> k.startsWith("command_") && score(nameTokens(v), said) != null }
    }

    /** The specs named by [phrase], best first and only the ones tied for best. [labels] adds each row's Settings label as a name. */
    fun find(specs: List<Spec>, labels: Map<String, String>, phrase: String, fits: (Kind) -> Boolean): List<Spec> {
        val said = tokens(phrase)
        if (said.isEmpty()) return emptyList()
        // Names first, then the fits test only on the specs a name matched (it can parse an amount or an option).
        val scored = specs.mapNotNull { sp ->
            (sp.names + listOfNotNull(labels[sp.key].takeUnless { sp.key.startsWith("command_") })).mapNotNull { score(nameTokens(it), said) }.maxOrNull()?.let { sp to it }
        }.filter { fits(it.first.kind) }
        val top = scored.maxOfOrNull { it.second } ?: return emptyList()
        return scored.filter { it.second == top }.map { it.first }.distinctBy { it.key }
    }

    // -- values --

    private val MAX_WORDS = setOf("max", "maximum", "highest", "longest", "most", "loudest", "fastest", "full")
    private val MIN_WORDS = setOf("min", "minimum", "lowest", "shortest", "least", "quietest", "slowest")
    private val NUMBER = Regex("^(\\d+(?:\\.\\d+)?)(?: (percent|per cent|times|x|seconds?|secs?|minutes?|mins?|hours?))?$")

    /** [raw] as an amount in [k]'s unit, clamped and snapped; null when it is not a number this setting takes. */
    fun amount(k: Kind.Amount, raw: String): Value.Amount? {
        val s = TimerCommand.digits(TimerCommand.norm(raw)).removePrefix("the ").removeSuffix(" x").trim()
        if (s in MAX_WORDS) return Value.Amount(k.max, 0)
        if (s in MIN_WORDS) return Value.Amount(k.min, 0)
        val inUnit: Double = when (k.unit) {
            AmountUnit.SECONDS, AmountUnit.MINUTES -> {
                val ms = TimerCommand.durationMs(s)
                if (ms != null) ms / (if (k.unit == AmountUnit.SECONDS) 1000.0 else 60_000.0)
                else NUMBER.matchEntire(s)?.takeIf { it.groupValues[2].isEmpty() }?.groupValues?.get(1)?.toDouble() ?: return null
            }
            else -> {
                val m = NUMBER.matchEntire(s) ?: return null
                val unit = m.groupValues[2]
                if (unit.isNotEmpty() && !(k.unit == AmountUnit.PERCENT && unit.startsWith("per")) && !(k.unit == AmountUnit.TIMES && (unit == "times" || unit == "x"))) return null
                m.groupValues[1].toDouble()
            }
        }
        val clamped = when { inUnit < k.min -> -1; inUnit > k.max -> 1; else -> 0 }
        val snapped = k.min + Math.round((inUnit.coerceIn(k.min, k.max) - k.min) / k.step) * k.step
        return Value.Amount(Math.round(snapped.coerceIn(k.min, k.max) * 1000.0) / 1000.0, clamped)
    }

    private val OPTION_LEAD = Regex("^(?:the |be )")

    fun option(k: Kind.Choice, raw: String): Option? {
        val s = TimerCommand.digits(TimerCommand.norm(raw)).replace(OPTION_LEAD, "").removeSuffix(" mode").trim()
        return k.options.firstOrNull { o -> o.words.any { it == s } || o.label.lowercase() == s || o.id == s }
    }

    /** A switch said of a choice: "off" picks the option called off; "on" the first other one ("turn on cues" is Tones). */
    private fun switchedOption(k: Kind.Choice, on: Boolean): Option? =
        if (on) k.options.firstOrNull { it.id != "off" && "off" !in it.words }?.takeIf { k.options.any { o -> o.id == "off" } }
        else k.options.firstOrNull { it.id == "off" || "off" in it.words }

    /** How the value is said back: "2 hours", "on", "70 percent", "1.2 times", "Spoken". */
    fun spoken(spec: Spec, v: Value): String = when (v) {
        is Value.On -> if (v.on) "on" else "off"
        is Value.Pick -> v.option.label
        is Value.Amount -> when ((spec.kind as Kind.Amount).unit) {
            AmountUnit.MINUTES -> TimerCommand.spoken(v.v.toLong() * 60_000L)
            AmountUnit.SECONDS -> num(v.v) + if (v.v == 1.0) " second" else " seconds"
            AmountUnit.PERCENT -> num(v.v) + " percent"
            AmountUnit.TIMES -> num(v.v) + " times"
            AmountUnit.NUMBER -> num(v.v)
        }
    }

    private fun num(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else String.format(java.util.Locale.US, "%.2f", d).trimEnd('0').trimEnd('.')

    fun nameOf(spec: Spec, labels: Map<String, String>) = labels[spec.key] ?: spec.names.first().replaceFirstChar { it.uppercase() }

    /** The confirmation: "Sleep timer is now 2 hours." with the range note when the value was clamped. */
    fun line(spec: Spec, labels: Map<String, String>, v: Value, already: Boolean): String {
        val name = nameOf(spec, labels)
        val value = spoken(spec, v)
        if (already) return "$name is already $value."
        val note = when ((v as? Value.Amount)?.clamped) { 1 -> ", the most it goes"; -1 -> ", the least it goes"; else -> "" }
        return "$name is now $value$note."
    }


    /** What to do with a [Said.To] or [Said.Switch]. Device marks ([Said.Private]) are decided by [device]. */
    fun decide(specs: List<Spec>, labels: Map<String, String>, said: Said, fromAssistant: Boolean): Outcome {
        val hits: List<Spec>
        val value: (Spec) -> Value?
        when (said) {
            is Said.Switch -> {
                hits = find(specs, labels, said.name) { it is Kind.Toggle || (it is Kind.Choice && switchedOption(it, said.on) != null) }
                value = { sp -> if (sp.kind is Kind.Choice) switchedOption(sp.kind, said.on)?.let { Value.Pick(it) } else Value.On(said.on) }
            }
            is Said.To -> {
                hits = find(specs, labels, said.name) { k ->
                    when (k) { is Kind.Amount -> amount(k, said.value) != null; is Kind.Choice -> option(k, said.value) != null; Kind.Toggle -> false }
                }
                value = { sp -> when (val k = sp.kind) { is Kind.Amount -> amount(k, said.value); is Kind.Choice -> option(k, said.value)?.let { Value.Pick(it) }; Kind.Toggle -> null } }
                if (hits.isEmpty()) {
                    // The setting is named but the value does not fit it: say what it takes instead of passing it on.
                    val named = find(specs, labels, said.name) { true }
                    if (named.size == 1) return Outcome.Say(takes(named[0], labels))
                }
            }
            is Said.Private, is Said.AppSwitch -> return Outcome.PassOn
        }
        // From the assistant, a phone command's words pass on: [[do: set an alarm for 7 am]] is not a setting (v0.73, emulator).
        if (hits.isEmpty()) return if (fromAssistant && !namesACommand(labels, (said as? Said.Switch)?.name ?: (said as Said.To).name)) Outcome.Say("I can't change that setting by voice. It can be changed in Settings.") else Outcome.PassOn
        if (hits.size > 1) return Outcome.Say(SettingsOpenCommand.didYouMean(hits.map { nameOf(it, labels) }))
        val spec = hits[0]
        if (fromAssistant && spec.userOnly) return Outcome.Say("${nameOf(spec, labels)} changes only when you ask for it yourself, or in Settings.")
        return value(spec)?.let { Outcome.Set(spec, it) } ?: Outcome.PassOn
    }

    /** "Sleep timer takes 15 minutes to 24 hours." / "Cue style takes Tones, Spoken or Off." */
    fun takes(spec: Spec, labels: Map<String, String>): String {
        val name = nameOf(spec, labels)
        return when (val k = spec.kind) {
            is Kind.Amount -> "$name takes ${spoken(spec, Value.Amount(k.min, 0))} to ${spoken(spec, Value.Amount(k.max, 0))}."
            is Kind.Choice -> "$name takes ${k.options.dropLast(1).joinToString(", ") { it.label }} or ${k.options.last().label}."
            Kind.Toggle -> "$name is on or off."
        }
    }

    // -- app lists --

    sealed class AppOutcome {
        /** [next] is the list's new stored set (READ: the apps NOT read; OPEN: the apps the assistant may open). */
        data class Change(val list: AppList, val pkg: String, val label: String, val next: Set<String>, val line: String, val already: Boolean) : AppOutcome()
        data class Say(val line: String) : AppOutcome()
        object PassOn : AppOutcome()
    }

    /**
     * [apps]: package to label of the apps the list can hold (READ: apps whose messages have arrived; OPEN: installed apps).
     * [stored]: the list as kept. Taking an app off the read list or the open list narrows what happens, and the assistant may
     * ask for it; putting one on widens it, so only the user's own words do that.
     */
    fun appSwitch(said: Said.AppSwitch, apps: Map<String, String>, stored: Set<String>, fromAssistant: Boolean): AppOutcome {
        val want = tokens(said.app)
        val hits = apps.entries.filter { (_, label) -> want.isNotEmpty() && covers(want, tokens(label)) }
        if (hits.isEmpty()) {
            if (!said.named) return AppOutcome.PassOn
            val known = apps.values.sortedBy { it.lowercase() }
            return AppOutcome.Say(when {
                said.list == AppList.OPEN -> "I don't see an app called ${said.app} on the phone."
                known.isEmpty() -> "No app has sent a message yet, so the list is empty."
                else -> "No messages have come from ${said.app}. The apps on the list are ${known.joinToString(", ")}."
            })
        }
        if (hits.size > 1) return AppOutcome.Say(SettingsOpenCommand.didYouMean(hits.map { it.value }))
        val (pkg, label) = hits[0].key to hits[0].value
        val widens = said.on
        if (fromAssistant && widens) return AppOutcome.Say(
            if (said.list == AppList.READ) "Reading $label messages aloud again changes only when you ask for it yourself, or in Settings."
            else "Letting me open $label changes only when you ask for it yourself, or in Settings.")
        val inStored = pkg in stored
        return when (said.list) {
            AppList.READ -> {
                val already = said.on != inStored  // stored holds the apps NOT read
                val next = if (said.on) stored - pkg else stored + pkg
                AppOutcome.Change(AppList.READ, pkg, label, next, when {
                    already && said.on -> "$label messages are already read aloud."
                    already -> "$label messages already aren't read aloud."
                    said.on -> "$label messages are read aloud again."
                    else -> "$label messages are no longer read aloud."
                }, already)
            }
            AppList.OPEN -> {
                val already = said.on == inStored
                val next = if (said.on) stored + pkg else stored - pkg
                AppOutcome.Change(AppList.OPEN, pkg, label, next, when {
                    already && said.on -> "I can already open $label."
                    already -> "I already can't open $label."
                    said.on -> "I can open $label now."
                    else -> "I won't open $label any more."
                }, already)
            }
        }
    }

    // -- device marks --

    data class DeviceRef(val id: String, val name: String, val kind: String, val connected: Boolean)

    sealed class DevicePick {
        data class One(val device: DeviceRef) : DevicePick()
        data class Say(val line: String) : DevicePick()
    }

    private val THIS = setOf("this", "this device", "current device", "the current device", "this headset", "these earbuds", "these headphones")
    private val CAR = setOf("car", "the car", "my car", "car stereo", "car audio")

    /** The device "mark <device> as private" names: "this device" (the connected one), "the car" (kind Car), or a close name. */
    fun device(phrase: String, devices: List<DeviceRef>): DevicePick {
        val p = TimerCommand.norm(phrase)
        val known = devices.filter { it.id != app.wakelark.wakeword.DeviceBook.PHONE_ID }
        if (p in setOf("phone", "the phone", "phone speaker", "the phone speaker", "phone alone")) return DevicePick.Say("The phone's own speaker is never private.")
        val pick = when {
            p in THIS -> known.filter { it.connected }
            p in CAR -> known.filter { it.kind == "Car" }.let { cars -> if (cars.size > 1) cars.filter { it.connected }.ifEmpty { cars } else cars }
            else -> tokens(p).filter { it != "device" }.let { said -> known.filter { covers(said, tokens(it.name)) } }
        }
        return when (pick.size) {
            1 -> DevicePick.One(pick[0])
            0 -> DevicePick.Say(if (known.isEmpty()) "No audio device has connected yet." else "I don't know a device called $phrase. Your devices are ${known.joinToString(", ") { it.name }}.")
            else -> DevicePick.Say(SettingsOpenCommand.didYouMean(pick.map { it.name }))
        }
    }

    fun privateLine(name: String, on: Boolean, already: Boolean): String = when {
        already && on -> "$name is already private."
        already -> "$name is already not private."
        on -> "$name is now private. Messages are read aloud there."
        else -> "$name is no longer private. Messages stay a silent notification there."
    }
}
