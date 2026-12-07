package app.wakelark.flashlight

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import app.wakelark.camera.CameraMode
import app.wakelark.util.AppLogger

/**
 * The back camera's flash unit as a torch (CameraManager.setTorchMode needs no camera permission).
 * State is tracked with a torch callback; while camera mode holds the camera, or any app opens
 * it, Android reports the torch unavailable and the answer is [FlashlightReply.Result.BUSY].
 */
object FlashlightControl {
    private const val TAG = "FlashlightControl"
    @Volatile private var watching = false
    @Volatile private var cameraId: String? = null
    @Volatile private var on: Boolean? = null
    @Volatile private var unavailable = false

    private fun findFlashCamera(cm: CameraManager): String? = try {
        cm.cameraIdList.firstOrNull { id ->
            val c = cm.getCameraCharacteristics(id)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
    } catch (e: Exception) { AppLogger.w(TAG, "camera list unreadable: ${e.message}"); null }

    private fun watch(context: Context, cm: CameraManager) {
        if (watching) return
        watching = true
        cm.registerTorchCallback(object : CameraManager.TorchCallback() {
            // Any camera coming back clears "unavailable": the unavailable and changed callbacks can arrive out of order.
            override fun onTorchModeChanged(id: String, enabled: Boolean) { unavailable = false; if (id == cameraId) on = enabled }
            override fun onTorchModeUnavailable(id: String) { if (id == cameraId) unavailable = true }
        }, Handler(Looper.getMainLooper()))
    }

    /**
     * Runs [cmd] and hands the result to [done]. The torch callback reports the current state a moment
     * after it is registered, so a first "toggle" waits for it (it would otherwise guess "off" while
     * the torch is already on from Quick Settings).
     */
    fun run(context: Context, cmd: FlashlightCommand, done: (FlashlightReply.Result) -> Unit) {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return done(FlashlightReply.Result.NO_FLASH)
        cameraId ?: findFlashCamera(cm)?.also { cameraId = it } ?: return done(FlashlightReply.Result.NO_FLASH)
        val probe = FlashlightReply.needsProbe(cmd, on, watching)
        watch(context, cm)
        if (probe) {
            Handler(Looper.getMainLooper()).postDelayed({ done(apply(cm, cmd)) }, PROBE_MS)
            return
        }
        done(apply(cm, cmd))
    }

    private const val PROBE_MS = 200L

    private fun apply(cm: CameraManager, cmd: FlashlightCommand): FlashlightReply.Result {
        val id = cameraId ?: return FlashlightReply.Result.NO_FLASH
        val want = FlashlightReply.wanted(cmd, on)
        // Camera mode holds the camera; Android would refuse, and says so late. Turning off is always allowed to try.
        if (want && (CameraMode.isOpen || CameraMode.isActive)) {
            AppLogger.i(TAG, "flashlight: camera mode is open")
            return FlashlightReply.Result.BUSY
        }
        return try {
            cm.setTorchMode(id, want)
            on = want
            AppLogger.i(TAG, "flashlight ${if (want) "on" else "off"}")
            if (want) FlashlightReply.Result.ON else FlashlightReply.Result.OFF
        } catch (e: CameraAccessException) {
            AppLogger.w(TAG, "flashlight refused: reason ${e.reason}")
            if (e.reason == CameraAccessException.CAMERA_IN_USE || e.reason == CameraAccessException.MAX_CAMERAS_IN_USE || unavailable) FlashlightReply.Result.BUSY
            else FlashlightReply.Result.ERROR
        } catch (e: IllegalArgumentException) {
            AppLogger.w(TAG, "flashlight: no flash unit on $id")
            FlashlightReply.Result.NO_FLASH
        }
    }
}
