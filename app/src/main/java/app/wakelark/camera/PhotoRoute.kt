package app.wakelark.camera

/**
 * Which camera a photo command uses. The camera screen owns the back camera while it is on
 * screen. When it exists but is stopped (locked phone, another app in front), a second binding
 * from the service would take the camera from it and leave the screen's controller unbound,
 * so the command is refused with a line instead.
 */
object PhotoRoute {
    enum class Use { ONE_SHOT, SCREEN_LOOK, SCREEN_SAVE, PAUSED_SCREEN }

    const val PAUSED_LINE = "The camera screen is paused. Say stop camera, then try again."

    fun of(cameraActive: Boolean, cameraOpen: Boolean, isLook: Boolean): Use = when {
        cameraActive -> if (isLook) Use.SCREEN_LOOK else Use.SCREEN_SAVE
        cameraOpen -> Use.PAUSED_SCREEN
        else -> Use.ONE_SHOT
    }

    /** A tap on the preview with an answer on screen goes back to the live view (the touch listener swallowed the click). */
    fun tapGoesLive(answerShown: Boolean): Boolean = answerShown
}
