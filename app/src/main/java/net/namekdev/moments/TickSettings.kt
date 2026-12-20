package net.namekdev.moments

const val INTERVAL_FLASH_MILLIS = 300L

enum class TickSound(val id: String, val labelRes: Int, val audioRes: Int, val durationMillis: Long) {
    NONE("none", R.string.sound_none, 0, 0),
    CLOCK("tick", R.string.sound_clock, R.raw.tick, 220),
    ELECTRIC_CLOCK("electric_clock", R.string.sound_electric_clock, R.raw.electric_clock, 140),
    TEMPLE_BLOCK("temple_block", R.string.sound_temple_block, R.raw.temple_block, 280),
    WOOD_BLOCK("wood_block", R.string.sound_wood_block, R.raw.wood_block, 220),
    WATER_DROP("water_drop", R.string.sound_water_drop, R.raw.water_drop, 260),
    SOFT_DRUM("soft_drum", R.string.sound_soft_drum, R.raw.soft_drum, 1_200),
    KALIMBA("kalimba", R.string.sound_kalimba, R.raw.kalimba, 1_500),
    TRIANGLE("triangle", R.string.sound_triangle, R.raw.triangle, 1_400),
    TONGUE_DRUM("tongue_drum", R.string.sound_tongue_drum, R.raw.tongue_drum, 2_500),
    CHIME("chime", R.string.sound_chime, R.raw.chime, 3_800),
    BELL("bell", R.string.sound_bell, R.raw.bell, 3_500),
    LOW_BELL("low_bell", R.string.sound_low_bell, R.raw.low_bell, 4_000),
    TINGSHA("tingsha", R.string.sound_tingsha, R.raw.tingsha, 2_900),
    BOWL("bowl", R.string.sound_bowl, R.raw.bowl, 4_000),
    GONG("gong", R.string.sound_gong, R.raw.gong, 4_000);

    // Silent sessions still leave the final flash visible. Audio also needs an output drain margin.
    val completionMillis: Long get() = if (this == NONE) INTERVAL_FLASH_MILLIS else durationMillis + 200L

    companion object {
        fun fromId(id: String?): TickSound = entries.firstOrNull { it.id == id } ?: CLOCK
    }
}

enum class LimitMode { COUNT, TIME }

data class TickSettings(
    val intervalSeconds: Int = 10,
    val repeatCount: Int = 10,
    val unlimited: Boolean = false,
    val sound: TickSound = TickSound.CLOCK,
    val limitMode: LimitMode = LimitMode.COUNT,
    val timeLimitSeconds: Int = 600,
    val boundarySound: TickSound = sound,
    val finishSound: TickSound = boundarySound,
) {
    init {
        require(intervalSeconds > 0 && repeatCount > 0 && timeLimitSeconds > 0)
    }

    val intervalMillis: Long get() = intervalSeconds.toLong() * 1_000L

    // The product of two positive Ints fits in Long seconds, but not always milliseconds.
    val durationSeconds: Long? get() = when {
        unlimited -> null
        limitMode == LimitMode.TIME -> timeLimitSeconds.toLong()
        else -> intervalSeconds.toLong() * repeatCount
    }

    fun remainingSeconds(elapsedMillis: Long): Long? =
        durationSeconds?.let { (it - elapsedMillis.coerceAtLeast(0) / 1_000).coerceAtLeast(0) }

    fun intervalRemainingSeconds(elapsedMillis: Long): Long {
        val untilBoundary = intervalSeconds - elapsedMillis.coerceAtLeast(0) / 1_000 % intervalSeconds
        return minOf(untilBoundary, remainingSeconds(elapsedMillis) ?: untilBoundary)
    }

    fun completedIntervals(elapsedMillis: Long): Long {
        val seconds = elapsedMillis.coerceAtLeast(0) / 1_000
        return minOf(seconds, durationSeconds ?: seconds) / intervalSeconds
    }
}

fun positiveWholeNumber(text: String): Int? {
    val number = text.trim()
    if (number.isEmpty() || number.any { it !in '0'..'9' }) return null
    return number.toIntOrNull()?.takeIf { it > 0 }
}

fun timeLimitSeconds(minutes: String, seconds: String): Int? {
    fun part(text: String): Int? = text.trim().takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()
    val m = part(minutes) ?: return null
    val s = part(seconds)?.takeIf { it < 60 } ?: return null
    return (m.toLong() * 60 + s).takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
}

fun intervalSecondsFromParts(minutes: Int, seconds: Int): Int? {
    if (minutes < 0 || seconds !in 0..59) return null
    return (minutes.toLong() * 60 + seconds).takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
}

fun formatInterval(seconds: Int): String {
    val value = seconds.coerceAtLeast(0)
    val minutes = (value / 60).toString().padStart(2, '0')
    val remainder = (value % 60).toString().padStart(2, '0')
    return "$minutes:$remainder"
}

fun formatTimer(seconds: Long): String {
    val value = seconds.coerceAtLeast(0)
    val minutes = (value / 60 % 60).toString().padStart(2, '0')
    val remainder = (value % 60).toString().padStart(2, '0')
    return if (value < 3_600) "$minutes:$remainder" else "${value / 3_600}:$minutes:$remainder"
}
