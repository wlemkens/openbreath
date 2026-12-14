package io.github.wlemkens.openbreath

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Instant

/**
 * Everything the app stores, and the pure logic over it. Split out of Prefs.kt for the iOS
 * port: this half names no platform at all, so it compiles for both. What stayed behind in
 * Prefs.kt is the DataStore plumbing and the goal arithmetic that still wants `java.time`.
 *
 * The stored shape is the thing this file is really about. Read the storage section of
 * CLAUDE.md before renaming a constant or moving a field — both have silently eaten a
 * practice log before.
 */

enum class SoundMode {
    /** A sound for the whole phase, riding the breath. Which one is [PhaseSound.voice]. */
    AMBIENT,

    /** One sound at the moment the phase ends. Which one is [PhaseSound.tone]. */
    MARKER,
    SILENT,
}

/** The continuous sounds. A group under [SoundMode.AMBIENT], as the tones are under MARKER. */
enum class AmbientVoice {
    WAVES,
    SOUNDWAVE,
}

/** The built-in marker sounds, used when the user hasn't pointed a phase at their own mp3. */
enum class MarkerTone {
    BELL,

    /** Pitched by phase — see [markerHz]. */
    GONG,

    /** A metronome's click, pitched by phase like the gong. */
    TICK,
}

/** What the breath cue on the session screen looks like. */
/**
 * Three of these draw the same turning lattice of points and differ only in how one point is
 * drawn — see `PointLook`. The names are stored, so they are added to rather than renamed.
 */
enum class CueStyle {
    /** Points packed into a core at the bottom of the breath, opening into a sphere at the top. */
    CLOUD,

    /** The same cloud, each point a white centre in a tight glow. */
    BUBBLES,

    /** The same again, the centre harder and the glow wider and fainter around it. */
    STARS,

    /** The plain gradient sphere. */
    GLOW,
}

@Serializable
data class PhaseSound(
    val mode: SoundMode = SoundMode.AMBIENT,
    val voice: AmbientVoice = AmbientVoice.WAVES,
    /** content:// URI of the user's own mp3. Null falls back to a synthesized [tone]. */
    val markerUri: String? = null,
    val tone: MarkerTone = MarkerTone.BELL,
)

@Serializable
data class Preset(
    val name: String = "Coherence 5.5",
    val inhaleMs: Int = 5500,
    val holdInMs: Int = 0,
    val exhaleMs: Int = 5500,
    val holdOutMs: Int = 0,
    val inhaleSound: PhaseSound = PhaseSound(),
    val holdInSound: PhaseSound = PhaseSound(),
    val exhaleSound: PhaseSound = PhaseSound(),
    val holdOutSound: PhaseSound = PhaseSound(),
) {
    fun soundOf(p: Phase) = when (p) {
        Phase.INHALE -> inhaleSound
        Phase.HOLD_IN -> holdInSound
        Phase.EXHALE -> exhaleSound
        Phase.HOLD_OUT -> holdOutSound
    }

    /** The one sound all four phases share, or null when they do not agree. */
    val commonSound: PhaseSound?
        get() = listOf(inhaleSound, holdInSound, exhaleSound, holdOutSound).distinct().singleOrNull()

    fun withSound(p: Phase, f: (PhaseSound) -> PhaseSound) = when (p) {
        Phase.INHALE -> copy(inhaleSound = f(inhaleSound))
        Phase.HOLD_IN -> copy(holdInSound = f(holdInSound))
        Phase.EXHALE -> copy(exhaleSound = f(exhaleSound))
        Phase.HOLD_OUT -> copy(holdOutSound = f(holdOutSound))
    }

    fun withDuration(p: Phase, ms: Int) = when (p) {
        Phase.INHALE -> copy(inhaleMs = ms)
        Phase.HOLD_IN -> copy(holdInMs = ms)
        Phase.EXHALE -> copy(exhaleMs = ms)
        Phase.HOLD_OUT -> copy(holdOutMs = ms)
    }

    /** "5.5 – 5.5", the same phrasing the log uses for a sitting already breathed. */
    val pattern: String get() = phasePattern(inhaleMs, holdInMs, exhaleMs, holdOutMs)

    /** Falls back to the default rather than throwing on a stored preset that adds up to zero. */
    val timing: Timing
        get() = runCatching { Timing(inhaleMs, holdInMs, exhaleMs, holdOutMs) }.getOrElse { Timing() }
}

@Serializable
data class Config(
    val presets: List<Preset> = DEFAULT_PRESETS,
    val activeIndex: Int = 0,
    val limitIsCycles: Boolean = false,
    val durationMs: Long = 5 * 60_000L,
    val cycles: Int = 20,
    val vibrate: Boolean = false,
    /** The torch brightens with the inhale and fades with the exhale. */
    val flashlight: Boolean = false,
    val muteNotifications: Boolean = false,
    /**
     * A bowl at the end of the session. On by default: the whole point of a timed meditation
     * is not having to check whether it is over, and with your eyes shut a silent ending
     * leaves you sitting there wondering.
     */
    val endSound: Boolean = true,
    /**
     * The three progress readouts, each independently hideable for a barer screen. Only the
     * dots to begin with: they say how far in you are without giving you anything to read, and
     * a number counting down is a thing to watch instead of a breath to take. Both others are
     * one switch away in Settings for anyone who wants them.
     *
     * Defaults, so they change nothing for a phone that has ever saved its settings — a stored
     * config carries all three explicitly, `encodeDefaults` being on.
     */
    val showTime: Boolean = false,
    val showDots: Boolean = true,
    val showBreaths: Boolean = false,
    val cue: CueStyle = CueStyle.CLOUD,
    /** How many points the cloud styles draw, and how big one is in dp. Not used by Glow. */
    val cuePoints: Int = DEFAULT_CUE_POINTS,
    val cueDot: Float = DEFAULT_CUE_DOT,
    /** Opaque ARGB. The bright end of the cue, and the colour of the breath dots. */
    val cueColor: Int = DEFAULT_CUE_COLOR,
    /** Draw the cue past what the picker can express — see `Color.vivid`. */
    val vividCue: Boolean = false,
    /** Which half of the settings screen was last open, so it opens there again. */
    val advancedSettings: Boolean = false,
    /**
     * Counted down after Start and before the first inhale, so the phone can be put down and
     * the eyes shut. Not part of the session: it is neither breathed nor logged, and pausing
     * during it leaves nothing behind. 0 begins immediately.
     */
    val leadInMs: Int = 4000,
    /**
     * The session bowl, struck as the lead-in begins: says the sitting has started, and is the
     * sound to set the volume by. Nothing to strike without a lead-in.
     */
    val startSound: Boolean = true,
) {
    val active: Preset get() = presets[activeIndex]

    val limit: Limit
        get() = if (limitIsCycles) Limit.Cycles(cycles) else Limit.Duration(durationMs)

    /** Keeps [active] and [activeIndex] safe to use unguarded everywhere else. */
    fun sane(): Config {
        // a stored index means nothing once the list it referred to is gone
        if (presets.isEmpty()) return copy(presets = DEFAULT_PRESETS, activeIndex = 0)
        return copy(activeIndex = activeIndex.coerceIn(0, presets.size - 1))
    }
}

/** The teal the app shipped with. */
const val DEFAULT_CUE_COLOR: Int = 0xFF5FD6C8.toInt()

// "Custom" is first, so the default activeIndex of 0 selects it: the Timing sliders are the only
// preset control Standard shows, and someone dragging them there is naming their own pattern
// rather than quietly redefining what "Box 4" means. Picking a named one in Advanced is the
// deliberate act that makes the sliders edit that instead.
internal val DEFAULT_PRESETS = listOf(
    Preset("Custom", 5500, 0, 5500, 0),
    Preset("Coherence 5.5", 5500, 0, 5500, 0),
    Preset("4-6", 4000, 0, 6000, 0),
    Preset("4-7-8", 4000, 7000, 8000, 0),
    Preset("Box 4", 4000, 4000, 4000, 4000),
)

// coerceInputValues so that retiring an enum constant costs that one field its default rather than
// failing the whole decode — the fallback below is all-or-nothing, and losing every saved preset
// over a renamed cue style is not a trade worth making
internal val json = Json {
    ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true
}

/**
 * One number to one decimal place, in whatever the platform calls a decimal separator. An
 * expect because `String.format` is the JVM's alone; a hand-rolled "divide and insert a dot"
 * would quietly write 5.5 to a reader whose keyboard, clock and every other app say 5,5.
 */
expect fun formatOneDecimal(value: Float): String

/**
 * One sitting, however much of it was actually breathed. The timing is copied in rather than
 * referenced: a preset that is renamed or re-timed later must not rewrite what was breathed.
 * The four phases default to 0 for entries logged before they were recorded — see [pattern].
 */
@Serializable
data class Entry(
    /** Epoch ms at which it was started. Doubles as its identity — see [logSession]. */
    val at: Long,
    val durationMs: Long,
    val preset: String,
    val inhaleMs: Int = 0,
    val holdInMs: Int = 0,
    val exhaleMs: Int = 0,
    val holdOutMs: Int = 0,
    /** Whole breaths finished. The tail of a part-breathed cycle is in [durationMs] only. */
    val cycles: Int = 0,
) {
    /** "5.5 – 5.5" or "4 – 7 – 8", in seconds. Empty for an entry logged before timings were. */
    val pattern: String get() = phasePattern(inhaleMs, holdInMs, exhaleMs, holdOutMs)
}

/**
 * The four phase lengths said in seconds — "5.5 – 5.5", "4 – 7 – 8". Shared by the log, which
 * says what was breathed, and the idle session screen, which says what is about to be.
 */
internal fun phasePattern(inhaleMs: Int, holdInMs: Int, exhaleMs: Int, holdOutMs: Int): String =
    listOf(inhaleMs, holdInMs, exhaleMs, holdOutMs)
        // a zero-length phase is one the breath never had, not one that took no time
        .filter { it > 0 }
        // whole seconds written whole; a decimal separator is the locale's business, so
        // trimming a trailing ".0" off the formatted string is not the way to do it
        .joinToString(" – ") { if (it % 1000 == 0) "${it / 1000}" else formatOneDecimal(it / 1000f) }

/** What to log for a sitting of [durationMs] on [preset], started at [at]. */
internal fun entryFor(at: Long, durationMs: Long, preset: Preset) = Entry(
    at = at,
    durationMs = durationMs,
    preset = preset.name,
    inhaleMs = preset.inhaleMs,
    holdInMs = preset.holdInMs,
    exhaleMs = preset.exhaleMs,
    holdOutMs = preset.holdOutMs,
    cycles = (durationMs / preset.timing.cycleMs).toInt(),
)

/** Shorter than this was a mistap, not a meditation. */
const val LOGGED_MIN_MS = 20_000L

// ponytail: one JSON blob rewritten per sitting, capped. Years of daily practice fit; move to a
// row store if it ever has to hold tens of thousands.
internal const val HISTORY_MAX = 2000

internal fun decodeHistory(stored: String?): List<Entry> =
    stored?.let { runCatching { json.decodeFromString<List<Entry>>(it) }.getOrNull() } ?: emptyList()

/**
 * The log with [entry] recorded, or unchanged if the sitting was too short to have been one.
 * Keyed on the start time, so pausing, resuming and finishing a single sitting keeps rewriting
 * one entry rather than logging three.
 */
internal fun List<Entry>.logging(entry: Entry): List<Entry> =
    if (entry.durationMs < LOGGED_MIN_MS) this
    else (filterNot { it.at == entry.at } + entry).takeLast(HISTORY_MAX)

/** What a [Goal] counts. The range is the metric's own: ten sittings and ten breaths differ. */
enum class GoalMetric(val min: Int, val max: Int, val step: Int) {
    SITTINGS(1, 10, 1),
    BREATHS(10, 300, 10),
    MINUTES(5, 120, 5),
}

enum class GoalPeriod {
    DAY,
    WEEK,
}

/**
 * One thing to aim at, e.g. one sitting a day or a hundred breaths a week. Several can be kept
 * at once, and they are counted from the log rather than tallied as you go — so setting one up
 * credits the practice you had already done, and changing your mind about it costs nothing.
 */
@Serializable
data class Goal(
    val id: Int,
    val metric: GoalMetric = GoalMetric.MINUTES,
    val period: GoalPeriod = GoalPeriod.DAY,
    val target: Int = 10,
) {
    fun reached(done: Int) = done >= target

    /** A target stored against one metric is nonsense against another. */
    fun sane() = copy(target = target.coerceIn(metric.min, metric.max))
}

/**
 * What "Add a goal" starts from: one sitting a day.
 *
 * Deliberately not [Goal]'s own default values. Those are what a *stored* goal falls back to for
 * a field it does not carry, so moving them would quietly re-read an old goal as something else
 * — the same trap as renaming a stored enum constant. This only ever affects a goal being made
 * now.
 *
 * One sitting a day rather than ten minutes a day because it is the smaller promise, and the
 * first goal someone sets is the one most worth being able to keep.
 */
internal fun newGoal(existing: List<Goal>) = Goal(
    id = (existing.maxOfOrNull { it.id } ?: 0) + 1,
    metric = GoalMetric.SITTINGS,
    period = GoalPeriod.DAY,
    target = 1,
)

/** What these sittings add up to in [metric]'s own unit. */
internal fun List<Entry>.tally(metric: GoalMetric): Int = when (metric) {
    GoalMetric.SITTINGS -> size
    // a sitting logged before breaths were counted contributes none, which is honest
    GoalMetric.BREATHS -> sumOf { it.cycles }
    GoalMetric.MINUTES -> (sumOf { it.durationMs } / 60_000L).toInt()
}

/** What the sittings since [since] add up to, in [goal]'s own unit. */
internal fun List<Entry>.towards(goal: Goal, since: Long): Int =
    filter { it.at >= since }.tally(goal.metric)

/**
 * Which day this reader's own calendar starts a week on. The one piece of `java.time` that
 * kotlinx-datetime deliberately does not carry: it holds no locale data at all, so a week
 * boundary has to be asked of the platform. Android reads it from the locale, iOS from
 * NSCalendar — and both are user-settable independently of language, which is the point.
 */
expect fun firstDayOfWeek(): DayOfWeek

/**
 * The date the period containing [date] began. A week starts where the reader's own calendar
 * starts it, the same as the day chips on a reminder.
 */
internal fun periodStartDate(period: GoalPeriod, date: LocalDate): LocalDate = when (period) {
    GoalPeriod.DAY -> date
    // previousOrSame(firstDayOfWeek), spelled out: how far back the week boundary is, which is
    // zero when today already is it
    GoalPeriod.WEEK ->
        date.minus((date.dayOfWeek.isoDayNumber - firstDayOfWeek().isoDayNumber + 7) % 7, DateTimeUnit.DAY)
}

/** The instant the current goal period began. */
internal fun periodStartMs(period: GoalPeriod, now: Instant, zone: TimeZone = TimeZone.currentSystemDefault()): Long =
    periodStartDate(period, now.toLocalDateTime(zone).date).atStartOfDayIn(zone).toEpochMilliseconds()

/**
 * How many periods in a row [goal] has been reached, counting back from now. The period in
 * progress cannot break a streak — a day you have not finished yet is not a day you failed —
 * so a run stands until a whole day or week goes by without reaching it. A daily goal is
 * also forgiven one missed day a week; see [dailyRun].
 */
internal fun List<Entry>.streak(
    goal: Goal,
    now: Instant,
    zone: TimeZone = TimeZone.currentSystemDefault(),
): Int {
    val reached = groupBy {
        periodStartDate(goal.period, Instant.fromEpochMilliseconds(it.at).toLocalDateTime(zone).date)
    }.filterValues { it.tally(goal.metric) >= goal.target }.keys
    val today = periodStartDate(goal.period, now.toLocalDateTime(zone).date)
    if (goal.period == GoalPeriod.DAY) return dailyRun(today) { it in reached }

    var at = today
    if (at !in reached) at = at.minus(1, DateTimeUnit.WEEK)
    var run = 0
    while (at in reached) {
        run++
        at = at.minus(1, DateTimeUnit.WEEK)
    }
    return run
}

/** At most one missed day in any this many is forgiven. */
private const val GRACE_EVERY_DAYS = 7

/**
 * Days on which [met] held, counting back from [today] — the one walk both daily streaks take.
 *
 * **One missed day in any seven is forgiven.** This is an app for lowering stress, and a year's
 * run lost to one bad day is the opposite of that. The forgiven day is not counted, so "30 days"
 * still means thirty days of practice. Two missed days in a row, or two within a week, end it.
 *
 * Still read straight out of the log, so nothing is stored and nothing has to migrate: it is
 * only ever more forgiving than the rule before it, so no run already counted gets shorter and
 * `celebrated` cannot overtake what the log now says.
 */
private fun dailyRun(today: LocalDate, met: (LocalDate) -> Boolean): Int {
    // today counts if it is already done, and cannot break the run if it is not: the day is
    // not over yet
    var at = if (met(today)) today else today.minus(1, DateTimeUnit.DAY)
    var forgiven: LocalDate? = null
    var run = 0
    while (true) {
        when {
            met(at) -> run++
            // a gap is only a gap with practice on its far side, and a week clear of the last one
            met(at.minus(1, DateTimeUnit.DAY)) &&
                (forgiven == null || at <= forgiven.minus(GRACE_EVERY_DAYS, DateTimeUnit.DAY)) -> forgiven = at
            else -> return run
        }
        at = at.minus(1, DateTimeUnit.DAY)
    }
}

/**
 * Whether every goal stands reached as things are now. Having no goals at all is not "done" —
 * a reminder that skips itself because nothing was ever asked for would simply never arrive.
 */
internal fun List<Goal>.allReached(
    history: List<Entry>,
    now: Instant,
    zone: TimeZone = TimeZone.currentSystemDefault(),
): Boolean =
    isNotEmpty() && all { it.reached(history.towards(it, periodStartMs(it.period, now, zone))) }

/**
 * Days in a row on which everything asked for that day was done. Weekly goals are left out:
 * one is unmet for most of its own week, so counting it would make a daily streak impossible.
 * With no daily goals set the bar is simply having practised, which is the figure the
 * achievements screen calls the current streak. The same missed day a week is forgiven.
 */
internal fun List<Entry>.allReachedStreak(
    goals: List<Goal>,
    now: Instant,
    zone: TimeZone = TimeZone.currentSystemDefault(),
): Int {
    val daily = goals.filter { it.period == GoalPeriod.DAY }.ifEmpty { listOf(EVERY_DAY) }
    val byDay = groupBy { Instant.fromEpochMilliseconds(it.at).toLocalDateTime(zone).date }
    fun met(day: LocalDate) =
        byDay[day].orEmpty().let { entries -> daily.all { entries.tally(it.metric) >= it.target } }

    return dailyRun(now.toLocalDateTime(zone).date, ::met)
}

/** The lengths worth marking. Past the last of them, every anniversary. */
private val MILESTONE_DAYS = listOf(3, 7, 30, 100, 182, 365, 500)

internal fun isMilestone(days: Int) = days in MILESTONE_DAYS || (days > 500 && days % 365 == 0)

/**
 * The milestone to celebrate for a [days]-long run, given the last one already celebrated —
 * the longest one reached rather than one landed on exactly, so a streak that passes a
 * milestone while the app is closed still gets its moment when it is next opened.
 */
internal fun dueMilestone(days: Int, celebrated: Int): Int? =
    (celebrated + 1..days).lastOrNull { isMilestone(it) }

/**
 * Every milestone earned so far, in the order they were reached.
 *
 * Read back out of [celebrated] rather than stored as a list of its own, which costs no new key
 * and no migration: [dueMilestone] only ever hands out the longest milestone reached, so
 * `celebrated` only ever grows, and every milestone at or below it has been passed.
 *
 * **A broken streak takes none of them away**, and that falls out of the same fact. The run is
 * counted back out of the log and can go to zero any day; `celebrated` is the high-water mark and
 * has nothing to do with today. Something earned is not something you can stop having earned.
 */
internal fun milestonesReached(celebrated: Int): List<Int> =
    MILESTONE_DAYS.filter { it <= celebrated } +
        // past the last named one, every anniversary — the same rule [isMilestone] applies
        generateSequence(730) { it + 365 }.takeWhile { it <= celebrated }

/** Practising at all, once a day, is a streak worth keeping whether or not a goal says so. */
internal val EVERY_DAY = Goal(id = 0, metric = GoalMetric.SITTINGS, period = GoalPeriod.DAY, target = 1)

/**
 * How often a [Reminder] comes back. The fortnightly pair go by the ISO week number rather than
 * counting from the day you set them, so "every odd week" means the same weeks to you as it does
 * to a wall planner.
 */
enum class Repeat {
    DAILY,
    WEEKLY,
    ODD_WEEKS,
    EVEN_WEEKS,
}

@Serializable
data class Reminder(
    /** Stable for the life of the reminder: it is also the alarm's request code. */
    val id: Int,
    val name: String = "Breathe",
    val hour: Int = 8,
    val minute: Int = 0,
    val repeat: Repeat = Repeat.DAILY,
    /** ISO days of the week, 1 = Monday. More than one is allowed. Ignored by [Repeat.DAILY]. */
    val days: Set<Int> = setOf(1),
    /** Rings the alarm tone over and over until dismissed, rather than sounding once. */
    val alarm: Boolean = false,
    /** Stays quiet when every goal is already reached — see [allReached]. */
    val onlyIfBehind: Boolean = false,
    val enabled: Boolean = true,
)

internal fun decodeGoals(stored: String?): List<Goal> =
    stored?.let { runCatching { json.decodeFromString<List<Goal>>(it) }.getOrNull() } ?: emptyList()

internal fun decodeReminders(stored: String?): List<Reminder> =
    stored?.let { runCatching { json.decodeFromString<List<Reminder>>(it) }.getOrNull() } ?: emptyList()
