package app.wakelark.settings

import app.wakelark.service.sliceAfter
import app.wakelark.service.sliceBefore
import app.wakelark.commands.PhoneCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCommandFamilyTest {
    @Test
    fun everySwitchableCommandIsInExactlyOneFamily() {
        for (c in PhoneCommand.entries.filter { it.switchable }) {
            assertEquals(c.id, 1, PhoneCommandFamily.entries.count { c in it.members })
        }
    }

    @Test
    fun noFixedCommandIsInAFamily() {
        for (c in PhoneCommand.entries.filter { !it.switchable }) assertNull(c.id, PhoneCommandFamily.of(c))
    }

    @Test
    fun theFamilySwitchWritesItsMembersInTheStoredFormat() {
        val f = PhoneCommandFamily.CAMERA
        val off = f.withAll(emptySet(), on = false)
        assertEquals(f.members.toSet(), off)
        assertEquals("camera_mode,photo,screenshot".split(',').toSet(), PhoneCommand.store(off).split(',').toSet())
        assertEquals(emptySet<PhoneCommand>(), f.withAll(off, on = true))
        // Other families' switches are left alone.
        val other = setOf(PhoneCommand.CALLS)
        assertEquals(other + f.members, f.withAll(other, on = false))
        assertEquals(other, f.withAll(other + f.members, on = true))
    }

    @Test
    fun stateAndTheTapOnTheFamilySwitch() {
        val f = PhoneCommandFamily.TIMERS
        assertEquals(PhoneCommandFamily.State.ALL_ON, f.state(emptySet()))
        assertEquals(PhoneCommandFamily.State.ALL_OFF, f.state(f.members.toSet()))
        val mixed = setOf(PhoneCommand.STOPWATCH)
        assertEquals(PhoneCommandFamily.State.SOME_ON, f.state(mixed))
        // A tap turns everything off unless everything is off already.
        assertEquals(f.members.toSet(), f.toggled(emptySet()))
        assertEquals(f.members.toSet(), f.toggled(mixed))
        assertEquals(emptySet<PhoneCommand>(), f.toggled(f.members.toSet()))
        assertEquals("3 of 4 on", f.count(mixed))
    }

    @Test
    fun permissionStateReadsLikeAnInstruction() {
        assertNull(PhoneCommandFamily.permissionLine(PhoneCommandFamily.Permission.CAMERA, true))
        assertNull(PhoneCommandFamily.permissionLine(PhoneCommandFamily.Permission.NONE, false))
        assertEquals("Camera not allowed. Tap to allow.", PhoneCommandFamily.permissionLine(PhoneCommandFamily.Permission.CAMERA, false))
        assertTrue(PhoneCommandFamily.permissionLine(PhoneCommandFamily.Permission.PHONE, false)!!.endsWith("Tap to allow."))
        assertTrue(PhoneCommandFamily.permissionLine(PhoneCommandFamily.Permission.LOCATION, false)!!.startsWith("Location"))
    }

    @Test
    fun talkBackHearsOnOrOffForEveryRow() {
        // The switches are hidden from TalkBack; the rows carry the state, set wherever the switches are.
        val src = java.io.File("src/main/java/app/wakelark/settings/PhoneCommandsActivity.kt").readText()
        val refresh = src.sliceAfter("private fun refresh() {").sliceBefore("\n    }\n")
        assertTrue(refresh.contains("setStateDescription(v.head, onOff(v.parent.isChecked))"))
        assertTrue(refresh.contains("setStateDescription(it, onOff(sw.isChecked))"))
    }
}
