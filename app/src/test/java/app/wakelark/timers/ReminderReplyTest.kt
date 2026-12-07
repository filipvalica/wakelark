package app.wakelark.timers

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class ReminderReplyTest {
    private val now = LocalDateTime.of(2026, 10, 29, 14, 0)
    private val zone = java.time.ZoneId.of("UTC")
    private fun ms(t: LocalDateTime) = t.atZone(zone).toInstant().toEpochMilli()
    private fun r(id: Int, label: String, at: LocalDateTime) = TimerManager.Timer(id, label, ms(at), 1000, remind = true)
    private val sam = r(1, "call Sam", LocalDateTime.of(2026, 10, 29, 17, 0))
    private val trash = r(2, "take out the trash", LocalDateTime.of(2026, 10, 30, 9, 0))
    private fun plan(c: ReminderCommand, l: List<TimerManager.Timer>) = ReminderReply.plan(c, l, now, zone)

    @Test
    fun setSpeaksTheTimeAndCreates() {
        val set = ReminderCommand.Set(LocalDateTime.of(2026, 10, 29, 17, 0), "call Sam")
        val o = plan(set, emptyList())
        assertEquals("I'll remind you at 5 PM to call Sam.", o.say)
        assertEquals(set, o.create)
        assertEquals("That time has already passed. Say a later time.", plan(ReminderCommand.Past("x"), emptyList()).say)
    }

    @Test
    fun queryListsUpToThree() {
        assertEquals("No reminders are set.", plan(ReminderCommand.Query, emptyList()).say)
        assertEquals("You have one reminder: call Sam at 5 PM.", plan(ReminderCommand.Query, listOf(sam)).say)
        assertEquals("You have 2 reminders: call Sam at 5 PM, and take out the trash tomorrow at 9 AM.", plan(ReminderCommand.Query, listOf(sam, trash)).say)
        val four = listOf(sam, trash, r(3, "a", now.plusHours(1)), r(4, "b", now.plusHours(2)))
        assertEquals("You have 4 reminders: call Sam at 5 PM, take out the trash tomorrow at 9 AM, and a at 3 PM, and 1 more.", plan(ReminderCommand.Query, four).say)
    }

    @Test
    fun cancel() {
        assertEquals("No reminders are set.", plan(ReminderCommand.Cancel(null, true), emptyList()).say)
        plan(ReminderCommand.Cancel("call sam", false), listOf(sam, trash)).let {
            assertEquals(listOf(sam), it.cancel); assertEquals("Cancelled the reminder to call Sam.", it.say)
        }
        assertEquals(listOf(sam, trash), plan(ReminderCommand.Cancel(null, true), listOf(sam, trash)).cancel)
        assertEquals("Cancelled all 2 reminders.", plan(ReminderCommand.Cancel(null, true), listOf(sam, trash)).say)
        assertEquals(listOf(trash), plan(ReminderCommand.Cancel(null, false), listOf(trash)).cancel)
        assertEquals(emptyList<TimerManager.Timer>(), plan(ReminderCommand.Cancel(null, false), listOf(sam, trash)).cancel)
        assertEquals("No reminder matches dentist.", plan(ReminderCommand.Cancel("dentist", false), listOf(sam)).say)
        assertEquals("Several reminders match: the reminder to call Sam, the reminder to take out the trash. Say which one.", plan(ReminderCommand.Cancel("a", false), listOf(sam, trash)).say)
    }
}
