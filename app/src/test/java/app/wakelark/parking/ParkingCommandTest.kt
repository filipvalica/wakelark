package app.wakelark.parking

import app.wakelark.parking.ParkingCommand.Expires
import app.wakelark.parking.ParkingCommand.Find
import app.wakelark.parking.ParkingCommand.Forget
import app.wakelark.parking.ParkingCommand.Save
import app.wakelark.parking.ParkingCommand.Walk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class ParkingCommandTest {
    private val twoPm = LocalTime.of(14, 0)
    private fun p(s: String, now: LocalTime = twoPm) = ParkingCommand.parse(s, now)
    private val h = 3_600_000L
    private val m = 60_000L

    @Test
    fun saves() {
        for (s in listOf(
            "remember where I parked", "Hey Isaac, remember where I parked", "I parked here", "I've parked", "I just parked",
            "save my parking spot", "mark where I left the car", "remember where my car is", "note the car's location",
            "remember this spot", "I'm parked here please", "can you remember where I parked",
        )) assertEquals(s, Save(withPhoto = false), p(s))
        for (s in listOf("remember where I parked and take a photo", "I parked here and take a picture of the spot", "save my parking spot and snap a pic"))
            assertEquals(s, Save(withPhoto = true), p(s))
    }

    @Test
    fun findsWalksAndForgets() {
        for (s in listOf("where did I park?", "where'd I park", "where's my car", "where is the car parked", "where did I leave my car", "find my car", "how far is my car", "which way is the car"))
            assertEquals(s, Find, p(s))
        for (s in listOf("walk me to my car", "take me to my car", "directions to the car", "walking directions back to my car", "navigate to my car", "take me back to the car please"))
            assertEquals(s, Walk, p(s))
        for (s in listOf("forget where I parked", "clear my parking spot", "delete the parking spot", "forget parking"))
            assertEquals(s, Forget, p(s))
    }

    @Test
    fun meterTimes() {
        assertEquals(Expires(3 * h), p("parking expires in 3 hours"))
        assertEquals(Expires(3 * h), p("parking expires in three hours"))
        assertEquals(Expires(90 * m), p("my parking runs out in an hour and a half"))
        assertEquals(Expires(45 * m), p("the meter expires in 45 minutes"))
        assertEquals(Expires(2 * h), p("parking is good for 2 hours"))
        assertEquals(Expires(2 * h + 15 * m), p("parking is paid for two hours and 15 minutes"))
        // "until 5" at 2 pm is 5 pm; at 6 pm it is 5 am.
        assertEquals(Expires(3 * h), p("parking is good until 5"))
        assertEquals(Expires(11 * h), p("parking is good until 5", LocalTime.of(18, 0)))
        assertEquals(Expires(3 * h + 30 * m), p("parking is good until 5:30"))
        assertEquals(Expires(3 * h + 30 * m), p("parking is good till five thirty"))
        assertEquals(Expires(3 * h), p("parking expires at 5 pm"))
        assertEquals(Expires(15 * h), p("parking expires at 5 a.m."))
        assertEquals(Expires(22 * h), p("parking is valid until noon"))
        assertEquals(Expires(4 * h), p("the meter runs until 18:00"))
        // Just past 2 pm, "until 2" is the coming 2 am, not a timer that is already over.
        assertEquals(Expires(12 * h - 30_000L), p("parking expires at 2", LocalTime.of(14, 0, 30)))
    }

    @Test
    fun notMeterTimes() {
        assertNull(p("parking expires in a bit"))
        assertNull(p("parking expires in 30 seconds"))
        assertNull(p("parking is good until tomorrow"))
        assertNull(p("parking is good until 25"))
    }

    @Test
    fun ordinarySentencesStayWithTheAssistant() {
        for (s in listOf(
            "I parked here yesterday and got a ticket, what do I do", "where can I park near the stadium", "is parking free on sundays",
            "remember to buy milk", "the car is parked outside", "how much is parking at the airport", "where did I put my keys",
            "find a car wash", "take me to the next step", "remember where I left my keys", "I parked the car in the garage last week",
            "set a timer for 20 minutes", "",
        )) assertNull(s, p(s))
    }

    @Test
    fun answersToTheOffer() {
        for (s in listOf("yes", "Yeah.", "sure", "yes please", "go ahead", "ok")) assertTrue(s, ParkingCommand.isYes(s))
        for (s in listOf("no", "no thanks", "not now", "I know where it is")) assertTrue(s, ParkingCommand.isNo(s))
        for (s in listOf("yes but what about the meter", "what time is it", "no wait where is it")) {
            assertFalse(s, ParkingCommand.isYes(s))
            assertFalse(s, ParkingCommand.isNo(s))
        }
    }
}
