package io.github.wlemkens.openbreath

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.wlemkens.openbreath.media.Res
import io.github.wlemkens.openbreath.media.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    config: Config,
    onChange: (Config) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val platform = LocalPlatform.current
    val files = platform.files
    val store = LocalStore.current
    val scope = rememberCoroutineScope()
    val preset = config.active
    val dnd = platform.focus
    val torch = platform.torch

    fun editPreset(f: (Preset) -> Preset) {
        onChange(config.copy(presets = config.presets.toMutableList().also { it[config.activeIndex] = f(preset) }))
    }

    val advanced = config.advancedSettings
    var renaming by remember { mutableStateOf(false) }
    // a null phase is all four at once: Standard sets one sound for the lot, and when the four
    // disagree it starts from the default rather than from whichever phase happens to be first
    fun editSound(phase: Phase?, f: (PhaseSound) -> PhaseSound) {
        if (phase != null) {
            editPreset { it.withSound(phase, f) }
        } else {
            val next = f(preset.commonSound ?: PhaseSound())
            editPreset { p -> Phase.entries.fold(p) { acc, ph -> acc.withSound(ph) { next } } }
        }
    }
    fun pickMp3(phase: Phase?) = files.pickAudio { handle ->
        if (handle != null) editSound(phase) { it.copy(markerUri = handle, mode = SoundMode.MARKER) }
    }

    // what the import found, held until it has been agreed to: an import overwrites settings
    // and can never be undone from inside the app, so nothing is applied on the file picker's
    // say-so alone
    var pendingImport by remember { mutableStateOf<Backup?>(null) }
    var backupMessage by remember { mutableStateOf<String?>(null) }

    // the file is written before it is offered anywhere to put it, because reading the store is
    // the part that suspends and a picker callback is not a place to start a coroutine
    fun exportBackup() = scope.launch {
        val backup = store.exportBackup(Clock.System.now().toEpochMilliseconds())
        val saved = getString(Res.string.backup_saved, backup.summary())
        val failed = getString(Res.string.backup_write_failed)
        files.exportText(backupFileName(), encodeBackup(backup)) { ok ->
            backupMessage = if (ok) saved else failed
        }
    }

    fun importBackup() = files.importText { text ->
        // a cancelled picker says nothing at all; a file that opens but is not a backup says so.
        // Telling those apart matters — one is a decision, the other is a mistake to correct
        if (text != null) {
            pendingImport = decodeBackup(text)
            if (pendingImport == null) scope.launch { backupMessage = getString(Res.string.backup_not_ours) }
        }
    }

    LazyColumn(
        modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(Res.string.settings_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onBack) { Text(stringResource(Res.string.action_done)) }
            }
        }
        item {
            // remembered, so the screen opens where it was left: someone who works in Advanced
            // should not have to find it again every time
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !advanced,
                    onClick = { onChange(config.copy(advancedSettings = false)) },
                    label = { Text(stringResource(Res.string.settings_standard)) },
                )
                FilterChip(
                    selected = advanced,
                    onClick = { onChange(config.copy(advancedSettings = true)) },
                    label = { Text(stringResource(Res.string.settings_advanced)) },
                )
            }
        }

        // Advanced: Standard shows the Timing sliders alone, which edit whichever preset is
        // active — "Custom" until someone picks another here
        if (advanced) item { SectionLabel(stringResource(Res.string.settings_section_preset)) }
        if (advanced) item {
            // FlowRow, not Row: the preset count and their names are both user data, so a
            // single line runs off the screen edge as soon as there are a few
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                config.presets.forEachIndexed { i, p ->
                    FilterChip(
                        selected = i == config.activeIndex,
                        onClick = { onChange(config.copy(activeIndex = i)) },
                        label = { Text(p.name) },
                    )
                }
            }
        }
        if (advanced) item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssistChip(onClick = { renaming = true }, label = { Text(stringResource(Res.string.settings_rename)) })
                val copySuffix = stringResource(Res.string.settings_preset_copy, preset.name)
                AssistChip(
                    onClick = {
                        val copy = preset.copy(name = copySuffix)
                        onChange(config.copy(presets = config.presets + copy, activeIndex = config.presets.size))
                    },
                    label = { Text(stringResource(Res.string.settings_duplicate)) },
                )
                if (config.presets.size > 1) {
                    AssistChip(
                        onClick = {
                            onChange(
                                config.copy(
                                    presets = config.presets.filterIndexed { i, _ -> i != config.activeIndex },
                                    activeIndex = 0,
                                )
                            )
                        },
                        label = { Text(stringResource(Res.string.action_delete)) },
                    )
                }
            }
        }

        item { SectionLabel(stringResource(Res.string.settings_section_timing)) }
        for (phase in Phase.entries) {
            item(key = "time-${phase.name}") {
                val isHold = phase == Phase.HOLD_IN || phase == Phase.HOLD_OUT
                SecondsSlider(
                    // both holds are labelled "Hold"; say which one
                    label = stringResource(phase.longLabel),
                    ms = preset.timing.durationOf(phase),
                    // a breath needs an actual inhale and exhale; holds may be skipped
                    minMs = if (isHold) 0 else 1000,
                    maxMs = 20_000,
                    onChange = { editPreset { p -> p.withDuration(phase, it) } },
                )
            }
        }
        item {
            Text(
                stringResource(
                    Res.string.settings_one_breath,
                    formatOneDecimal(preset.timing.cycleMs / 1000f),
                    formatOneDecimal(60_000f / preset.timing.cycleMs),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (advanced) item {
            // in Timing rather than a section of its own: it is the one length here that is not
            // breathed, and it is still a length of the thing you just pressed Start on
            SecondsSlider(
                label = stringResource(Res.string.settings_lead_in),
                ms = config.leadInMs,
                minMs = 0,
                maxMs = 20_000,
                onChange = { onChange(config.copy(leadInMs = it)) },
            )
        }

        // straight after the lengths above, and in Standard it still follows Timing: the sound
        // sections in between are the only thing that moved
        item { SectionLabel(stringResource(Res.string.settings_section_length)) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !config.limitIsCycles,
                    onClick = { onChange(config.copy(limitIsCycles = false)) },
                    label = { Text(stringResource(Res.string.settings_by_time)) },
                )
                FilterChip(
                    selected = config.limitIsCycles,
                    onClick = { onChange(config.copy(limitIsCycles = true)) },
                    label = { Text(stringResource(Res.string.settings_by_breaths)) },
                )
            }
        }
        item {
            if (config.limitIsCycles) {
                LabelledSlider(
                    label = stringResource(Res.string.settings_breaths),
                    value = config.cycles.toFloat(),
                    range = 1f..100f,
                    steps = 98,
                    readout = "${config.cycles}",
                    onStep = { dir -> onChange(config.copy(cycles = (config.cycles + dir).coerceIn(1, 100))) },
                    onChange = { onChange(config.copy(cycles = it.roundToInt())) },
                )
            } else {
                LabelledSlider(
                    label = stringResource(Res.string.settings_minutes),
                    value = config.durationMs / 60_000f,
                    range = 1f..60f,
                    steps = 58,
                    readout = stringResource(Res.string.settings_minutes_readout, (config.durationMs / 60_000L).toInt()),
                    onStep = { dir ->
                        val min = (config.durationMs / 60_000L + dir).coerceIn(1L, 60L)
                        onChange(config.copy(durationMs = min * 60_000L))
                    },
                    onChange = { onChange(config.copy(durationMs = (it.roundToInt() * 60_000L))) },
                )
            }
            val total = config.limit.totalMs(preset.timing)
            Text(
                stringResource(
                    Res.string.settings_rounds_up,
                    mmss(total),
                    (total / preset.timing.cycleMs).toInt(),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Standard: one sound for the whole breath. Advanced still sets each phase, and when
        // it has left them disagreeing this shows nothing selected until a mode is picked here
        if (!advanced) item { SectionLabel(stringResource(Res.string.settings_section_sound)) }
        if (!advanced) item {
            SoundPicker(
                label = null,
                sound = preset.commonSound,
                files = files,
                onPick = { pickMp3(null) },
                onEdit = { f -> editSound(null, f) },
            )
        }

        if (advanced) item { SectionLabel(stringResource(Res.string.settings_section_sound_per_phase)) }
        if (advanced) for (phase in Phase.entries) {
            item(key = "sound-${phase.name}") {
                SoundPicker(
                    label = stringResource(phase.longLabel),
                    sound = preset.soundOf(phase),
                    files = files,
                    onPick = { pickMp3(phase) },
                    onEdit = { f -> editSound(phase, f) },
                )
            }
        }

        item { SectionLabel(stringResource(Res.string.settings_section_during)) }
        // a switch for hardware the machine hasn't got is just a puzzle; the setting stays stored
        // either way, so a phone that does have one still finds it turned on
        if (platform.haptics.supported) {
            item {
                ToggleRow(stringResource(Res.string.settings_vibrate), config.vibrate) {
                    onChange(config.copy(vibrate = it))
                }
            }
        }
        if (torch.available) {
            item {
                ToggleRow(stringResource(Res.string.settings_flashlight), config.flashlight) {
                    onChange(config.copy(flashlight = it))
                }
            }
        }
        // nothing to strike it on without a count
        if (config.leadInMs > 0) item {
            ToggleRow(stringResource(Res.string.settings_start_bowl), config.startSound) {
                onChange(config.copy(startSound = it))
            }
        }
        item {
            ToggleRow(stringResource(Res.string.settings_end_bowl), config.endSound) {
                onChange(config.copy(endSound = it))
            }
        }
        item {
            if (dnd.supported) {
                ToggleRow(stringResource(Res.string.settings_silence), config.muteNotifications) {
                    onChange(config.copy(muteNotifications = it))
                }
            }
            if (dnd.supported && config.muteNotifications && !dnd.granted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(Res.string.settings_needs_dnd),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = { dnd.requestAccess() }) { Text(stringResource(Res.string.action_grant)) }
                }
            }
        }

        if (advanced) item { SectionLabel(stringResource(Res.string.settings_section_cue)) }
        if (advanced) item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CueStyle.entries.forEach { style ->
                    FilterChip(
                        selected = config.cue == style,
                        onClick = {
                            // a count and a size that suit a sky of stars suit a packed cloud
                            // rather less, so picking a style starts it at what it was tuned at
                            onChange(
                                config.copy(
                                    cue = style,
                                    cuePoints = DEFAULT_CUE_POINTS,
                                    cueDot = DEFAULT_CUE_DOT,
                                ),
                            )
                        },
                        label = { Text(stringResource(style.label)) },
                    )
                }
            }
        }
        // the sphere draws no points, so it has neither to set
        if (advanced && config.cue != CueStyle.GLOW) item {
            // Logarithmic: the difference between 20 points and 60 is the whole character of the
            // cue, and between 1000 and 1040 is nothing at all. Linear spends most of the travel
            // on the half of the range where nothing changes.
            LabelledSlider(
                label = stringResource(Res.string.settings_points),
                value = ln(config.cuePoints.toFloat()),
                range = ln(MIN_CUE_POINTS.toFloat())..ln(MAX_CUE_POINTS.toFloat()),
                steps = 0,
                readout = "${config.cuePoints}",
                onChange = {
                    val n = exp(it).roundToInt().coerceIn(MIN_CUE_POINTS, MAX_CUE_POINTS)
                    onChange(config.copy(cuePoints = n))
                },
            )
            LabelledSlider(
                label = stringResource(Res.string.settings_point_size),
                value = config.cueDot,
                range = MIN_CUE_DOT..MAX_CUE_DOT,
                steps = 0,
                readout = "${formatOneDecimal(config.cueDot)}×",
                onChange = { onChange(config.copy(cueDot = it)) },
            )
        }
        if (advanced) item { CueColour(config.cueColor) { onChange(config.copy(cueColor = it)) } }
        if (advanced) item {
            ToggleRow(stringResource(Res.string.settings_vivid), config.vividCue) { onChange(config.copy(vividCue = it)) }
            Text(
                stringResource(Res.string.settings_vivid_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item { SectionLabel(stringResource(Res.string.settings_section_progress)) }
        item {
            ToggleRow(stringResource(Res.string.settings_dots), config.showDots) { onChange(config.copy(showDots = it)) }
        }
        // a clock and a tally are the two things a meditation is better off not counting for
        // you, so they are here for whoever wants them rather than in front of everyone
        if (advanced) item {
            ToggleRow(stringResource(Res.string.settings_time_remaining), config.showTime) { onChange(config.copy(showTime = it)) }
        }
        if (advanced) item {
            ToggleRow(stringResource(Res.string.settings_breath_count), config.showBreaths) { onChange(config.copy(showBreaths = it)) }
        }
        // Advanced: moving a log between phones is a thing you go looking for, and Import is
        // the one control here that can overwrite what you already have. Neither belongs in
        // front of someone who opened Settings to lengthen their exhale.
        if (advanced) item { SectionLabel(stringResource(Res.string.settings_section_backup)) }
        if (advanced) item {
            Text(
                stringResource(Res.string.backup_blurb),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (advanced) item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { exportBackup() }) { Text(stringResource(Res.string.backup_export)) }
                // application/json alone hides backups on the phones whose file picker types
                // them octet-stream, which is most of them once a file has been off the device
                TextButton(onClick = { importBackup() }) { Text(stringResource(Res.string.backup_import)) }
            }
        }
        // last, and only under Advanced: it is here to be quoted in a bug report, not read
        if (advanced) item { SectionLabel(stringResource(Res.string.settings_section_build)) }
        if (advanced) item {
            Text(
                // the commit is the part that actually answers "which build is this": a version
                // says what was intended, a sha says what the binary was made of
                stringResource(Res.string.settings_build, platform.version, BUILD_SHA),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item { HorizontalDivider(Modifier.padding(vertical = 24.dp)) }
    }

    pendingImport?.let { backup ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text(stringResource(Res.string.backup_import_title)) },
            text = {
                // the same sentence the export message uses, so the two cannot drift apart
                val what by produceState("", backup) { value = backup.summary() }
                Text(stringResource(Res.string.backup_import_body, what))
            },
            confirmButton = {
                Button(onClick = {
                    pendingImport = null
                    scope.launch {
                        backupMessage = runCatching {
                            store.importBackup(backup)
                            getString(Res.string.backup_imported)
                        }.getOrElse { getString(Res.string.backup_import_failed) }
                    }
                }) { Text(stringResource(Res.string.backup_import)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingImport = null }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }

    backupMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { backupMessage = null },
            title = { Text(stringResource(Res.string.backup_title)) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { backupMessage = null }) { Text(stringResource(Res.string.action_ok)) }
            },
        )
    }

    if (renaming) {
        var draft by remember { mutableStateOf(preset.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(Res.string.settings_preset_name)) },
            text = {
                OutlinedTextField(value = draft, onValueChange = { draft = it }, singleLine = true)
            },
            confirmButton = {
                Button(onClick = {
                    val name = draft.trim().ifEmpty { preset.name }
                    editPreset { it.copy(name = name) }
                    renaming = false
                }) { Text(stringResource(Res.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { renaming = false }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }
}

/**
 * One phase's sound, or all four at once. A null [sound] is Standard's "the phases disagree":
 * nothing is selected and no sub-choice is offered until a mode is picked, which sets the lot.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SoundPicker(
    label: String?,
    sound: PhaseSound?,
    files: Files,
    onPick: () -> Unit,
    onEdit: ((PhaseSound) -> PhaseSound) -> Unit,
) {
    Column(Modifier.padding(vertical = 4.dp)) {
        if (label != null) Text(label, style = MaterialTheme.typography.bodyMedium)
        // four modes no longer fit a line on a narrow phone
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SoundMode.entries.forEach { mode ->
                FilterChip(
                    selected = sound?.mode == mode,
                    onClick = { onEdit { it.copy(mode = mode) } },
                    label = { Text(stringResource(mode.label)) },
                )
            }
        }
        if (sound?.mode == SoundMode.AMBIENT) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AmbientVoice.entries.forEach { voice ->
                    FilterChip(
                        selected = sound.voice == voice,
                        onClick = { onEdit { it.copy(voice = voice) } },
                        label = { Text(stringResource(voice.label)) },
                    )
                }
            }
        }
        if (sound?.mode == SoundMode.MARKER) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (files.canPickAudio) {
                    TextButton(onClick = onPick) {
                        Text(
                            stringResource(
                                if (sound.markerUri == null) Res.string.settings_choose_mp3
                                else Res.string.action_change
                            )
                        )
                    }
                }
                Text(
                    sound.markerUri?.let { files.audioName(it) }
                        ?: stringResource(Res.string.settings_built_in, stringResource(sound.tone.label).lowercase()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (sound.markerUri != null) {
                    TextButton(onClick = { onEdit { it.copy(markerUri = null) } }) {
                        Text(stringResource(Res.string.action_clear))
                    }
                }
            }
            // only meaningful while no mp3 of their own is standing in for it
            if (sound.markerUri == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MarkerTone.entries.forEach { tone ->
                        FilterChip(
                            selected = sound.tone == tone,
                            onClick = { onEdit { it.copy(tone = tone) } },
                            label = { Text(stringResource(tone.label)) },
                        )
                    }
                }
            }
        }
    }
}

/** Half-second granularity: finer than that is not something a breath can follow. */
@Composable
private fun SecondsSlider(label: String, ms: Int, minMs: Int, maxMs: Int, onChange: (Int) -> Unit) {
    LabelledSlider(
        label = label,
        value = ms / 500f,
        range = (minMs / 500f)..(maxMs / 500f),
        steps = (maxMs - minMs) / 500 - 1,
        readout = "${formatOneDecimal(ms / 1000f)} s",
        onStep = { dir -> onChange((ms + dir * 500).coerceIn(minMs, maxMs)) },
        onChange = { onChange(it.roundToInt() * 500) },
    )
}

/**
 * The bright end of the breath cue, and the colour of the progress dots. Hue/saturation/brightness
 * rather than three RGB sliders: picking a colour by eye means moving one thing at a time, and on
 * RGB every axis drags the other two along with it.
 */
@Composable
private fun CueColour(argb: Int, onChange: (Int) -> Unit) {
    // Seeded once. Nothing outside this row edits the stored colour while it is on screen, and
    // reading it back each time would snap a fully desaturated colour's hue to red, since grey
    // has no hue to recover.
    val seed = remember { argbToHsv(argb) }
    var h by remember { mutableFloatStateOf(seed[0]) }
    var s by remember { mutableFloatStateOf(seed[1]) }
    var v by remember { mutableFloatStateOf(seed[2]) }
    val picked = hsvToArgb(h, s, v)
    // on release, not on every frame of the drag: the cue is not on this screen to follow along,
    // and a slider at 60fps would be 60 DataStore writes a second
    val commit = { onChange(picked) }

    Column {
        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(Color(picked)))
            Text(
                stringResource(Res.string.settings_cue_and_dots),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
            TextButton(onClick = {
                val reset = argbToHsv(DEFAULT_CUE_COLOR)
                h = reset[0]; s = reset[1]; v = reset[2]
                onChange(DEFAULT_CUE_COLOR)
            }) { Text(stringResource(Res.string.action_reset)) }
        }
        val hue = stringResource(Res.string.settings_hue)
        val saturation = stringResource(Res.string.settings_saturation)
        val brightness = stringResource(Res.string.settings_brightness)
        LabelledSlider(hue, h, 0f..360f, 0, "${h.roundToInt()}°", commit) { h = it }
        LabelledSlider(saturation, s, 0f..1f, 0, "${(s * 100).roundToInt()}%", commit) { s = it }
        LabelledSlider(brightness, v, 0f..1f, 0, "${(v * 100).roundToInt()}%", commit) { v = it }
    }
}

@Composable
internal fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
