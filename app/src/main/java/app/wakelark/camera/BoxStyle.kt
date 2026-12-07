package app.wakelark.camera

/**
 * How a look box is drawn by role (pure, so the table is tested on the JVM): the pick green, the
 * item to skip red, everything else the amber the overlay always used. Colours are opaque ARGB
 * ints. The chip also carries a mark so the meaning does not rest on colour alone.
 */
object BoxStyle {
    const val AMBER = 0xFFFFC400.toInt()
    const val GREEN = 0xFF00C853.toInt()
    const val RED = 0xFFFF3B30.toInt()
    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    fun colour(role: BoxRole): Int = when (role) {
        BoxRole.PICK -> GREEN
        BoxRole.AVOID -> RED
        BoxRole.OTHER -> AMBER
    }

    /** Chip text: black on the light fills, white on red. */
    fun chipTextColour(role: BoxRole): Int = if (role == BoxRole.AVOID) WHITE else BLACK

    /** The chip's words: a mark for pick and avoid, then the label (or a bare mark when the label is empty). */
    fun chipLabel(shownLabel: String, role: BoxRole): String = when (role) {
        BoxRole.PICK -> if (shownLabel.isBlank()) "✓" else "✓ $shownLabel"
        BoxRole.AVOID -> if (shownLabel.isBlank()) "✕" else "✕ $shownLabel"
        BoxRole.OTHER -> shownLabel
    }
}
