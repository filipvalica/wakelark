package app.wakelark.camera

/**
 * One gate for every copy the app puts in the shared gallery (camera looks, zoom shots, voice
 * look pictures, screenshots), governed by the setting "Keep a copy in the gallery".
 * [ifEnabled] runs [save] only when the setting is on.
 */
object GalleryCopy {
    fun <T> ifEnabled(enabled: Boolean, save: () -> T?): T? = if (enabled) save() else null

    /**
     * Whether a picture is written to the shared gallery. A picture the user asked to keep ("take a
     * photo") always is; one that only goes to the assistant follows "Save pictures sent to the
     * assistant". Every capture path asks this instead of saving first (v54: voice looks ignored it).
     */
    fun toGallery(sentToAssistant: Boolean, enabled: Boolean): Boolean = !sentToAssistant || enabled
}
