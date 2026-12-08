package dev.infusion.core.domain.home

object SpotlightAmbientInterval {

    val ALLOWED_MINUTES: List<Int> = listOf(0, 1, 2, 5, 10, 15, 30)

    const val DEFAULT_MINUTES: Int = HomePresentationDefaults.SPOTLIGHT_AMBIENT_MINUTES

    const val MILLIS_PER_MINUTE: Long = 60_000L

    fun isAllowed(minutes: Int): Boolean = minutes in ALLOWED_MINUTES

    fun sanitize(minutes: Int): Int = if (isAllowed(minutes)) minutes else DEFAULT_MINUTES

    fun armsDeadline(minutes: Int): Boolean = sanitize(minutes) > 0

    fun intervalMs(minutes: Int): Long = sanitize(minutes).toLong() * MILLIS_PER_MINUTE

    fun choiceLabel(minutes: Int): String = when (sanitize(minutes)) {
        0 -> "Off"
        1 -> "1 minute"
        else -> "${sanitize(minutes)} minutes"
    }

    fun valueLabel(minutes: Int): String = choiceLabel(minutes)
}
