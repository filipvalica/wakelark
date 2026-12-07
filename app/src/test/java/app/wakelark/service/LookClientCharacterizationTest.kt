package app.wakelark.service

import app.wakelark.camera.LookAnswer
import app.wakelark.camera.ZoomRetry
import app.wakelark.service.SourceGuard.fn
import app.wakelark.service.SourceGuard.src
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Characterization of the two look paths before they share one LookClient (row 392, refactor 4 in the backlog
 * text, refactor 3 in this build's list). Today there are two zoom-and-reask loops:
 *  - camera mode: runLook -> zoomRound -> zoomShots (recursive), answers through onLookAnswer and the frozen frame;
 *  - one-shot look ("take a picture of that plate"): runTargetLook -> targetLook (a while loop), answers a line of text.
 * THE 45 s RETAKE CAP EXISTS ON THE ONE-SHOT PATH ONLY. Camera mode calls ZoomRetry.retake without the elapsed
 * time, so it is limited by MAX_SHOTS (3) alone and has no overall timeout. The refactor's "put the cap on both"
 * changes camera mode, so it is a behaviour change with its own test, not part of the move.
 *
 * Not covered: the HTTP (AssistantApiClient.look), bitmap decode and JPEG sizes, the camera sources, the 9 s per-still
 * timeouts, the gallery save, and the spoken result. Those need a drive with the camera open.
 */
class LookClientCharacterizationTest {
    private val look = src("camera/LookRunner.kt")

    // -- the shared decision --------------------------------------------------------------------

    @Test fun retakeTable() {
        // blurred, shots taken, elapsed -> retake
        assertTrue(ZoomRetry.retake(true, 1, 0))
        assertTrue(ZoomRetry.retake(true, 2, 0))
        assertFalse(ZoomRetry.retake(true, 3, 0))
        assertFalse(ZoomRetry.retake(false, 1, 0))
        assertTrue(ZoomRetry.retake(true, 1, ZoomRetry.RETAKE_UNTIL_MS - 1))
        assertFalse(ZoomRetry.retake(true, 1, ZoomRetry.RETAKE_UNTIL_MS))
        assertEquals(3, ZoomRetry.MAX_SHOTS)
        assertEquals(45_000L, ZoomRetry.RETAKE_UNTIL_MS)
        assertEquals(75_000L, ZoomRetry.ONE_SHOT_CAP_MS)
    }

    /** Both loops, as they call it today: [passElapsed] false is camera mode, true is the one-shot look. */
    private fun shotsTaken(passElapsed: Boolean, msPerShot: Long): Int {
        var shots = 0
        var now = 0L
        while (true) {
            shots++
            now += msPerShot
            if (ZoomRetry.retake(true, shots, if (passElapsed) now else 0L)) continue
            return shots
        }
    }

    @Test fun anAlwaysBlurredSubjectTakesThreeShotsInCameraModeWhateverTheTime() {
        assertEquals(3, shotsTaken(passElapsed = false, msPerShot = 5_000))
        assertEquals(3, shotsTaken(passElapsed = false, msPerShot = 60_000))    // no cap: a slow link is not cut off
    }

    @Test fun theOneShotLookStopsStartingRetakesAfterFortyFiveSeconds() {
        assertEquals(3, shotsTaken(passElapsed = true, msPerShot = 10_000))
        assertEquals(2, shotsTaken(passElapsed = true, msPerShot = 25_000))     // second answer lands at 50 s
        assertEquals(1, shotsTaken(passElapsed = true, msPerShot = 46_000))
    }

    // -- which path passes what -----------------------------------------------------------------

    @Test fun theCapIsPassedByTheOneShotPathOnly() {
        val camera = fn(look, "zoomShots")
        assertTrue(camera.contains("ZoomRetry.retake(a2.blurred, shot)"))
        assertFalse(camera.contains("startedMs"))
        assertFalse(camera.contains("ONE_SHOT_CAP_MS"))
        val oneShot = fn(look, "targetLook")
        assertTrue(oneShot.contains("ZoomRetry.retake(a2.blurred, shots, SystemClock.elapsedRealtime() - startedMs)"))
        assertTrue(fn(look, "runTargetLook").contains("withTimeoutOrNull(ZoomRetry.ONE_SHOT_CAP_MS)"))
    }

    @Test fun cameraModeAsksForOneZoomRoundThenRetakesInsideIt() {
        // The first look may answer zoom_to; zoomRound plans once and takes shot 1; each blurred answer recurses with shot + 1.
        assertTrue(fn(look, "lookOnce").contains("else if (a.request == LookAnswer.ZOOM_TO) zoomRound(t, baseUrl, token, source, a)"))
        val round = fn(look, "zoomRound")
        assertTrue(round.contains("zoomShots(t, baseUrl, token, source, plan, 1)"))
        assertTrue(round.contains("lookFailed(t, \"I couldn't zoom in on that. Move closer and say look.\")"))   // no box or no zoom info
        val shots = fn(look, "zoomShots")
        assertTrue(shots.contains("zoomShots(t, baseUrl, token, source, plan, shot + 1)"))
        assertTrue(shots.contains("lookBody(bytes, crop.width, crop.height, t.text, zoomed = true)"))
        assertTrue(shots.contains("LookAnswer.parse(r.json, crop.width, crop.height, zoomed = true)"))
        // Order of the outcomes: unreadable, retake, blurred after the last shot, answer.
        val a = shots.indexOf("a2 == null ->"); val b = shots.indexOf("ZoomRetry.retake("); val c = shots.indexOf("a2.blurred -> lookFailed(t, ZoomRetry.STILL_BLURRED)"); val d = shots.indexOf("else -> onLookAnswer(t, crop, bytes, a2)")
        assertTrue(a in 0 until b && b < c && c < d)
        assertTrue(shots.contains("I couldn't get a closer picture. Move closer and say look."))
        assertTrue(shots.contains("I couldn't get an answer about the picture."))
    }

    @Test fun theOneShotLookAsksTwiceAtMostAndAnswersALine() {
        val body = fn(look, "targetLook")
        assertTrue(body.contains("val a1 = ask(wideBytes, wide.width, wide.height, false)"))
        assertTrue(body.contains("ask(bytes, crop.width, crop.height, true)"))
        assertTrue(body.contains("if (a1.handOff)"))                                                           // not about the view: the assistant takes it
        assertTrue(body.contains("a1.request != LookAnswer.ZOOM_TO || box == null || info == null"))
        assertTrue(body.contains("I couldn't get close enough to read that."))                                  // zoom asked, nothing to zoom with
        assertTrue(body.contains("while (true)"))
        assertTrue(body.contains("a2.blurred -> ZoomRetry.STILL_BLURRED"))
        assertTrue(body.contains("a2 == null -> \"I took the picture but couldn't get an answer about it.\""))
        assertTrue(body.contains("I couldn't get a closer picture."))
        // The one-shot path saves each zoomed still to the gallery (when the setting is on); camera mode does not.
        assertTrue(body.contains("LookGallery.saveIfEnabled(copies, service, bytes, \"zoom\")"))
        assertFalse(fn(look, "zoomShots").contains("LookGallery"))
    }

    @Test fun bothPathsMarkTheZoomedPictureAndNeverAskForAnotherZoom() {
        val lookBody = fn(look, "lookBody")
        assertTrue(lookBody.contains(".also { if (zoomed) it.put(\"zoomed\", true) }"))
        val zoomedAnswer = LookAnswer.parse("""{"say":"x","request":"zoom_to","crop":[1,1,40,40]}""", 100, 100, zoomed = true)!!
        assertNull(zoomedAnswer.request)
        assertNull(LookAnswer.parse("""{"say":"x","request":"closer"}""", 100, 100, zoomed = true)!!.request)
        // hold_still survives a zoomed parse: it is what the retake reads.
        assertTrue(LookAnswer.parse("""{"say":"x","request":"hold_still"}""", 100, 100, zoomed = true)!!.blurred)
        // The unzoomed first answer keeps it, which is what starts the round.
        assertEquals(LookAnswer.ZOOM_TO, LookAnswer.parse("""{"say":"x","request":"zoom_to","crop":[1,1,40,40]}""", 100, 100)!!.request)
    }

    @Test fun lookFailedClearsTheQueueAndSaysTheLineInBothCameraPaths() {
        val body = fn(look, "lookFailed")
        assertTrue(body.contains("lookQueue.clear()"))
        assertTrue(body.contains("CameraMode.setStatus(CameraMode.Status.IDLE)"))
        assertTrue(body.contains("sayLocal(say)"))
    }
}
