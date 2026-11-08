package org.bindx.runtime.common.ui

import android.content.Context
import android.os.Environment
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import java.io.File

/**
 * Text-to-Speech Pre-processing & Normalization Rule Options (TTS-02, TTS-02.8).
 */
data class TtsRuleOptions(
    val preset: String = "Casual",
    val voicePrompt: String = "Default (US)",
    val autoSpeak: String = AUTO_SPEAK_OFF,
    val codeBlocks: Boolean = false,
    val acronyms: Boolean = false,
    val mathSymbols: Boolean = false,
    val currencies: Boolean = true,
    val units: Boolean = true,
    val numbersDates: Boolean = false,
    val emojiVerbalization: Boolean = true,
    val urlsPaths: Boolean = false,
    val homographs: Boolean = true,
    val leetspeak: Boolean = false,
    val mixedAudio: Boolean = false,
) {
    val isMixedAudio: Boolean
        get() = autoSpeak == AUTO_SPEAK_NATIVE_MIXED || mixedAudio
    /** A preset other than None with at least one rule class turned on. */
    fun hasActiveRules(): Boolean = preset != "None" && (
        codeBlocks || acronyms || mathSymbols || currencies || units || numbersDates ||
            emojiVerbalization || urlsPaths || homographs || leetspeak
        )

    companion object {
        const val AUTO_SPEAK_OFF = "Off"
        const val AUTO_SPEAK_ANSWER_ONLY = "Answer Only"
        const val AUTO_SPEAK_THINKING_ANSWER = "Thinking + Answer"
        const val AUTO_SPEAK_NATIVE_MIXED = "Native Mixed (Answer)"

        fun fromPreset(preset: String, voicePrompt: String = "Default (US)", autoSpeak: String = AUTO_SPEAK_OFF): TtsRuleOptions = when (preset) {
            "None" -> TtsRuleOptions(
                preset = "None",
                autoSpeak = autoSpeak,
                voicePrompt = voicePrompt,
                codeBlocks = false,
                acronyms = false,
                mathSymbols = false,
                currencies = false,
                units = false,
                numbersDates = false,
                emojiVerbalization = false,
                urlsPaths = false,
                homographs = false,
                leetspeak = false,
            )

            "Developer" -> TtsRuleOptions(
                preset = "Developer",
                autoSpeak = autoSpeak,
                voicePrompt = voicePrompt,
                codeBlocks = true,
                acronyms = true,
                mathSymbols = true,
                currencies = true,
                units = true,
                numbersDates = false,
                emojiVerbalization = false,
                urlsPaths = true,
                homographs = true,
                leetspeak = false,
            )

            "Accessibility" -> TtsRuleOptions(
                preset = "Accessibility",
                autoSpeak = autoSpeak,
                voicePrompt = voicePrompt,
                codeBlocks = false,
                acronyms = true,
                mathSymbols = true,
                currencies = true,
                units = true,
                numbersDates = false,
                emojiVerbalization = true,
                urlsPaths = true,
                homographs = true,
                leetspeak = false,
            )

            else -> TtsRuleOptions(
                preset = "Casual",
                autoSpeak = autoSpeak,
                voicePrompt = voicePrompt,
                codeBlocks = false,
                acronyms = false,
                mathSymbols = false,
                currencies = true,
                units = true,
                numbersDates = false,
                emojiVerbalization = true,
                urlsPaths = false,
                homographs = true,
                leetspeak = false,
            )
        }

        fun determinePreset(
            codeBlocks: Boolean,
            acronyms: Boolean,
            mathSymbols: Boolean,
            currencies: Boolean = true,
            units: Boolean = true,
            numbersDates: Boolean = false,
            emojiVerbalization: Boolean,
            urlsPaths: Boolean,
            homographs: Boolean,
            leetspeak: Boolean = false,
        ): String {
            val allFalse = !codeBlocks && !acronyms && !mathSymbols && !currencies && !units && !numbersDates && !emojiVerbalization && !urlsPaths && !homographs && !leetspeak
            if (allFalse) return "None"

            val casual = fromPreset("Casual")
            if (codeBlocks == casual.codeBlocks && acronyms == casual.acronyms && mathSymbols == casual.mathSymbols &&
                currencies == casual.currencies && units == casual.units && numbersDates == casual.numbersDates &&
                emojiVerbalization == casual.emojiVerbalization && urlsPaths == casual.urlsPaths &&
                homographs == casual.homographs && leetspeak == casual.leetspeak
            ) {
                return "Casual"
            }

            val dev = fromPreset("Developer")
            if (codeBlocks == dev.codeBlocks && acronyms == dev.acronyms && mathSymbols == dev.mathSymbols &&
                currencies == dev.currencies && units == dev.units && numbersDates == dev.numbersDates &&
                emojiVerbalization == dev.emojiVerbalization && urlsPaths == dev.urlsPaths &&
                homographs == dev.homographs && leetspeak == dev.leetspeak
            ) {
                return "Developer"
            }

            val acc = fromPreset("Accessibility")
            if (codeBlocks == acc.codeBlocks && acronyms == acc.acronyms && mathSymbols == acc.mathSymbols &&
                currencies == acc.currencies && units == acc.units && numbersDates == acc.numbersDates &&
                emojiVerbalization == acc.emojiVerbalization && urlsPaths == acc.urlsPaths &&
                homographs == acc.homographs && leetspeak == acc.leetspeak
            ) {
                return "Accessibility"
            }

            return "Custom"
        }

        const val RULE_NUMBERS = "numbers"

        /** Comma-separated manifest tokens. Only [RULE_NUMBERS] is applied. */
        fun preferredRules(csv: String?): Set<String> = csv.orEmpty().split(',').map { it.trim().lowercase() }.filter { it == RULE_NUMBERS }.toSet()

        /**
         * Turns on classes named by the model manifest. A saved preset is left alone.
         * `None` stays empty.
         */
        fun applyPreferred(options: TtsRuleOptions, preferred: Set<String>): TtsRuleOptions {
            if (preferred.isEmpty() || options.preset == "None") return options
            val numbers = options.numbersDates || RULE_NUMBERS in preferred
            if (numbers == options.numbersDates) return options
            return options.copy(
                numbersDates = numbers,
                preset = determinePreset(
                    codeBlocks = options.codeBlocks,
                    acronyms = options.acronyms,
                    mathSymbols = options.mathSymbols,
                    currencies = options.currencies,
                    units = options.units,
                    numbersDates = numbers,
                    emojiVerbalization = options.emojiVerbalization,
                    urlsPaths = options.urlsPaths,
                    homographs = options.homographs,
                    leetspeak = options.leetspeak,
                ),
            )
        }
    }
}

/**
 * Shared preferences persistence for TTS options (shared between :bindx-service and Spoke Chat).
 */
object TtsOptionsPrefs {
    const val PREFS_NAME = "bindx_tts_tuning_prefs"

    fun load(context: Context, modelId: String, preferredRules: Set<String> = emptySet()): TtsRuleOptions {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = sp.contains("preset_$modelId")
        val preset = sp.getString("preset_$modelId", "Casual") ?: "Casual"
        val rawVoice = sp.getString("voice_prompt_$modelId", "Default (US)") ?: "Default (US)"
        val rawAutoSpeak = sp.getString("auto_speak_$modelId", TtsRuleOptions.AUTO_SPEAK_OFF) ?: TtsRuleOptions.AUTO_SPEAK_OFF
        val mixedAudio = sp.getBoolean("mixed_audio_$modelId", false)
        val autoSpeak = if (mixedAudio && (rawAutoSpeak == TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY || rawAutoSpeak == TtsRuleOptions.AUTO_SPEAK_NATIVE_MIXED)) {
            TtsRuleOptions.AUTO_SPEAK_NATIVE_MIXED
        } else {
            rawAutoSpeak
        }
        val voicePrompt = when (rawVoice.lowercase()) {
            "default", "default-voice" -> "Default (US)"
            "aria" -> "Aria (US)"
            "herald" -> "Herald (US)"
            "narrator" -> "Narrator (US)"
            else -> rawVoice
        }
        val base = if (preset != "Custom") {
            TtsRuleOptions.fromPreset(preset, voicePrompt, autoSpeak).copy(mixedAudio = mixedAudio)
        } else {
            customOptions(modelId, voicePrompt, autoSpeak, sp).copy(mixedAudio = mixedAudio)
        }
        return if (saved || preferredRules.isEmpty()) base else TtsRuleOptions.applyPreferred(base, preferredRules)
    }

    private fun customOptions(modelId: String, voicePrompt: String, autoSpeak: String, sp: android.content.SharedPreferences): TtsRuleOptions = TtsRuleOptions(
        preset = "Custom",
        voicePrompt = voicePrompt,
        autoSpeak = autoSpeak,
        codeBlocks = sp.getBoolean("dial_code_$modelId", false),
        acronyms = sp.getBoolean("dial_acronym_$modelId", false),
        mathSymbols = sp.getBoolean("dial_math_$modelId", false),
        currencies = sp.getBoolean("dial_currencies_$modelId", true),
        units = sp.getBoolean("dial_units_$modelId", true),
        numbersDates = sp.getBoolean("dial_numbers_$modelId", false),
        emojiVerbalization = sp.getBoolean("dial_emoji_$modelId", true),
        urlsPaths = sp.getBoolean("dial_urls_$modelId", false),
        homographs = sp.getBoolean("dial_homographs_$modelId", true),
        leetspeak = sp.getBoolean("dial_leetspeak_$modelId", true),
    )

    fun save(context: Context, modelId: String, options: TtsRuleOptions) {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putString("preset_$modelId", options.preset)
            .putString("voice_prompt_$modelId", options.voicePrompt)
            .putString("auto_speak_$modelId", options.autoSpeak)
            .putBoolean("mixed_audio_$modelId", options.isMixedAudio)
            .putBoolean("dial_code_$modelId", options.codeBlocks)
            .putBoolean("dial_acronym_$modelId", options.acronyms)
            .putBoolean("dial_math_$modelId", options.mathSymbols)
            .putBoolean("dial_currencies_$modelId", options.currencies)
            .putBoolean("dial_units_$modelId", options.units)
            .putBoolean("dial_numbers_$modelId", options.numbersDates)
            .putBoolean("dial_emoji_$modelId", options.emojiVerbalization)
            .putBoolean("dial_urls_$modelId", options.urlsPaths)
            .putBoolean("dial_homographs_$modelId", options.homographs)
            .putBoolean("dial_leetspeak_$modelId", options.leetspeak)
            .apply()
    }
}

/**
 * Shared TTS Options Component for ModelTuningSheet (:bindx-service) and ModelSelectorSheet (Spoke Chat).
 */
@Composable
fun TtsOptionsContent(
    options: TtsRuleOptions,
    onOptionsChanged: (TtsRuleOptions) -> Unit,
    availableVoicePrompts: List<String> = emptyList(),
    isPhononModel: Boolean = true,
    supportsMixedAudio: Boolean = false,
    /** Benchmark settings apply rules only; the voice stays on each candidate. */
    showVoice: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var voiceMenuExpanded by remember { mutableStateOf(false) }
    var presetMenuExpanded by remember { mutableStateOf(false) }
    var autoSpeakMenuExpanded by remember { mutableStateOf(false) }
    var dialsExpanded by remember { mutableStateOf(false) }

    val accentGreen = Color(0xFF4DD0A7)
    val cardBackground = Color(0xFF1E1E1E)
    val effectiveVoicePrompts = remember(availableVoicePrompts) {
        VoiceNames.normalizeAndGroup(availableVoicePrompts.ifEmpty { listOf("Default (US)") })
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // Auto-Speak Output Dropdown
        Text(
            text = "Auto-Speak Output",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF9E9E9E),
        )
        Spacer(modifier = Modifier.height(6.dp))

        Box(modifier = Modifier.fillMaxWidth()) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = cardBackground,
                border = BorderStroke(1.dp, Color(0xFF333333)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { autoSpeakMenuExpanded = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = accentGreen,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = options.autoSpeak,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                    Icon(
                        Icons.Default.ArrowDropDown,
                        contentDescription = null,
                        tint = Color.LightGray,
                    )
                }
            }

            DropdownMenu(
                expanded = autoSpeakMenuExpanded,
                onDismissRequest = { autoSpeakMenuExpanded = false },
            ) {
                val availableModes = if (supportsMixedAudio) {
                    listOf(
                        TtsRuleOptions.AUTO_SPEAK_OFF,
                        TtsRuleOptions.AUTO_SPEAK_NATIVE_MIXED,
                        TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY,
                        TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER,
                    )
                } else {
                    listOf(
                        TtsRuleOptions.AUTO_SPEAK_OFF,
                        TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY,
                        TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER,
                    )
                }
                availableModes.forEach { mode ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = mode,
                                fontSize = 13.sp,
                                fontWeight = if (options.autoSpeak == mode) FontWeight.Bold else FontWeight.Normal,
                                color = if (options.autoSpeak == mode) accentGreen else Color.White,
                            )
                        },
                        onClick = {
                            autoSpeakMenuExpanded = false
                            val isMixed = mode == TtsRuleOptions.AUTO_SPEAK_NATIVE_MIXED
                            onOptionsChanged(options.copy(autoSpeak = mode, mixedAudio = isMixed))
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Voice Prompt Dropdown (Phonon or LFM3 mixed audio models)
        if (showVoice && (isPhononModel || supportsMixedAudio)) {
            Text(
                text = "Voice",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF9E9E9E),
            )
            Spacer(modifier = Modifier.height(6.dp))

            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = cardBackground,
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { voiceMenuExpanded = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.RecordVoiceOver,
                                contentDescription = null,
                                tint = accentGreen,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = options.voicePrompt.ifBlank { effectiveVoicePrompts.firstOrNull() ?: "Default (US)" },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                        Icon(
                            Icons.Default.ArrowDropDown,
                            contentDescription = null,
                            tint = Color.LightGray,
                        )
                    }
                }

                DropdownMenu(
                    expanded = voiceMenuExpanded,
                    onDismissRequest = { voiceMenuExpanded = false },
                ) {
                    effectiveVoicePrompts.forEach { voice ->
                        DropdownMenuItem(
                            text = { Text(voice, fontSize = 13.sp) },
                            onClick = {
                                voiceMenuExpanded = false
                                onOptionsChanged(options.copy(voicePrompt = voice))
                            },
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Rule Style Presets Dropdown
        Text(
            text = "Rule Style Presets",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF9E9E9E),
        )
        Spacer(modifier = Modifier.height(6.dp))

        Box(modifier = Modifier.fillMaxWidth()) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = cardBackground,
                border = BorderStroke(1.dp, Color(0xFF333333)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { presetMenuExpanded = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = null,
                            tint = accentGreen,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = options.preset,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                    Icon(
                        Icons.Default.ArrowDropDown,
                        contentDescription = null,
                        tint = Color.LightGray,
                    )
                }
            }

            DropdownMenu(
                expanded = presetMenuExpanded,
                onDismissRequest = { presetMenuExpanded = false },
            ) {
                listOf("None", "Casual", "Developer", "Accessibility", "Custom").forEach { presetName ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = presetName,
                                fontSize = 13.sp,
                                fontWeight = if (options.preset == presetName) FontWeight.Bold else FontWeight.Normal,
                                color = if (options.preset == presetName) accentGreen else Color.White,
                            )
                        },
                        onClick = {
                            presetMenuExpanded = false
                            if (presetName == "Custom") {
                                onOptionsChanged(options.copy(preset = "Custom"))
                                dialsExpanded = true
                            } else {
                                onOptionsChanged(TtsRuleOptions.fromPreset(presetName, options.voicePrompt, options.autoSpeak))
                            }
                        },
                    )
                }
            }
        }



        Spacer(modifier = Modifier.height(14.dp))

        // Expandable Text Pre-processing Dials
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = cardBackground,
            border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { dialsExpanded = !dialsExpanded },
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = accentGreen, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Text Normalization Dials (${if (dialsExpanded) "Hide" else "Customize"})",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
                Icon(
                    imageVector = if (dialsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Color.Gray,
                )
            }
        }

        AnimatedVisibility(visible = dialsExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RuleDialToggle(
                    title = "Code blocks & syntax",
                    subtitle = "Read programming tokens and keywords aloud",
                    checked = options.codeBlocks,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = checked,
                            acronyms = options.acronyms,
                            mathSymbols = options.mathSymbols,
                            currencies = options.currencies,
                            units = options.units,
                            numbersDates = options.numbersDates,
                            emojiVerbalization = options.emojiVerbalization,
                            urlsPaths = options.urlsPaths,
                            homographs = options.homographs,
                            leetspeak = options.leetspeak,
                        )
                        onOptionsChanged(options.copy(codeBlocks = checked, preset = autoPreset))
                    },
                )
                RuleDialToggle(
                    title = "Acronyms & initialisms",
                    subtitle = "Spell initialisms that are not dictionary words",
                    checked = options.acronyms,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = options.codeBlocks,
                            acronyms = checked,
                            mathSymbols = options.mathSymbols,
                            currencies = options.currencies,
                            units = options.units,
                            numbersDates = options.numbersDates,
                            emojiVerbalization = options.emojiVerbalization,
                            urlsPaths = options.urlsPaths,
                            homographs = options.homographs,
                            leetspeak = options.leetspeak,
                        )
                        onOptionsChanged(options.copy(acronyms = checked, preset = autoPreset))
                    },
                )
                RuleDialToggle(
                    title = "Math & scientific symbols",
                    subtitle = "Voice formulas, superscripts, and scientific exponents",
                    checked = options.mathSymbols,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = options.codeBlocks,
                            acronyms = options.acronyms,
                            mathSymbols = checked,
                            currencies = options.currencies,
                            units = options.units,
                            numbersDates = options.numbersDates,
                            emojiVerbalization = options.emojiVerbalization,
                            urlsPaths = options.urlsPaths,
                            homographs = options.homographs,
                            leetspeak = options.leetspeak,
                        )
                        onOptionsChanged(options.copy(mathSymbols = checked, preset = autoPreset))
                    },
                )
                RuleDialToggle(
                    title = "Currencies & monetary units",
                    subtitle = "Expand $, €, £, ¥/Y, ₽, ₹, ₩, ₿, ¢ and world currencies into words",
                    checked = options.currencies,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = options.codeBlocks,
                            acronyms = options.acronyms,
                            mathSymbols = options.mathSymbols,
                            currencies = checked,
                            units = options.units,
                            numbersDates = options.numbersDates,
                            emojiVerbalization = options.emojiVerbalization,
                            urlsPaths = options.urlsPaths,
                            homographs = options.homographs,
                            leetspeak = options.leetspeak,
                        )
                        onOptionsChanged(options.copy(currencies = checked, preset = autoPreset))
                    },
                )
                RuleDialToggle(
                    title = "Units & measurements",
                    subtitle = "Expand SI, electrical, acoustic, temperature, and American ft/in units",
                    checked = options.units,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = options.codeBlocks,
                            acronyms = options.acronyms,
                            mathSymbols = options.mathSymbols,
                            currencies = options.currencies,
                            units = checked,
                            numbersDates = options.numbersDates,
                            emojiVerbalization = options.emojiVerbalization,
                            urlsPaths = options.urlsPaths,
                            homographs = options.homographs,
                            leetspeak = options.leetspeak,
                        )
                        onOptionsChanged(options.copy(units = checked, preset = autoPreset))
                    },
                )
                RuleDialToggle(
                    title = "Numbers & raw digits",
                    subtitle = "Convert raw integers, decimals, and IP addresses to spoken words",
                    checked = options.numbersDates,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = options.codeBlocks,
                            acronyms = options.acronyms,
                            mathSymbols = options.mathSymbols,
                            currencies = options.currencies,
                            units = options.units,
                            numbersDates = checked,
                            emojiVerbalization = options.emojiVerbalization,
                            urlsPaths = options.urlsPaths,
                            homographs = options.homographs,
                            leetspeak = options.leetspeak,
                        )
                        onOptionsChanged(options.copy(numbersDates = checked, preset = autoPreset))
                    },
                )
                RuleDialToggle(
                    title = "Emoji verbalization",
                    subtitle = "Verbalize emoticons into descriptive phrases",
                    checked = options.emojiVerbalization,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = options.codeBlocks,
                            acronyms = options.acronyms,
                            mathSymbols = options.mathSymbols,
                            currencies = options.currencies,
                            units = options.units,
                            numbersDates = options.numbersDates,
                            emojiVerbalization = checked,
                            urlsPaths = options.urlsPaths,
                            homographs = options.homographs,
                            leetspeak = options.leetspeak,
                        )
                        onOptionsChanged(options.copy(emojiVerbalization = checked, preset = autoPreset))
                    },
                )
                RuleDialToggle(
                    title = "URLs & file paths",
                    subtitle = "Voice full web addresses and paths",
                    checked = options.urlsPaths,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = options.codeBlocks,
                            acronyms = options.acronyms,
                            mathSymbols = options.mathSymbols,
                            currencies = options.currencies,
                            units = options.units,
                            numbersDates = options.numbersDates,
                            emojiVerbalization = options.emojiVerbalization,
                            urlsPaths = checked,
                            homographs = options.homographs,
                            leetspeak = options.leetspeak,
                        )
                        onOptionsChanged(options.copy(urlsPaths = checked, preset = autoPreset))
                    },
                )
                RuleDialToggle(
                    title = "Homograph disambiguation",
                    subtitle = "Resolve ambiguous words by linguistic context (read/read, lead/lead)",
                    checked = options.homographs,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = options.codeBlocks,
                            acronyms = options.acronyms,
                            mathSymbols = options.mathSymbols,
                            currencies = options.currencies,
                            units = options.units,
                            numbersDates = options.numbersDates,
                            emojiVerbalization = options.emojiVerbalization,
                            urlsPaths = options.urlsPaths,
                            homographs = checked,
                            leetspeak = options.leetspeak,
                        )
                        onOptionsChanged(options.copy(homographs = checked, preset = autoPreset))
                    },
                )
                RuleDialToggle(
                    title = "Decode leetspeak",
                    subtitle = "Decode slang and alphanumeric substitutions (1337 -> leet, h4ck3r -> hacker, n00b -> noob)",
                    checked = options.leetspeak,
                    onCheckedChange = { checked ->
                        val autoPreset = TtsRuleOptions.determinePreset(
                            codeBlocks = options.codeBlocks,
                            acronyms = options.acronyms,
                            mathSymbols = options.mathSymbols,
                            currencies = options.currencies,
                            units = options.units,
                            numbersDates = options.numbersDates,
                            emojiVerbalization = options.emojiVerbalization,
                            urlsPaths = options.urlsPaths,
                            homographs = options.homographs,
                            leetspeak = checked,
                        )
                        onOptionsChanged(options.copy(leetspeak = checked, preset = autoPreset))
                    },
                )
            }
        }
    }
}

@Composable
private fun RuleDialToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFF161616),
        border = BorderStroke(1.dp, Color(0xFF242424)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                Text(subtitle, fontSize = 10.sp, color = Color(0xFF888888))
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF00E676),
                    checkedTrackColor = Color(0xFF1B3828),
                    uncheckedThumbColor = Color.Gray,
                    uncheckedTrackColor = Color(0xFF262626),
                ),
            )
        }
    }
}

/**
 * Modal dialog for tuning TTS parameters from Spoke Chat or Service UI.
 */
@Composable
fun TtsOptionsDialog(
    context: Context,
    modelId: String,
    modelDisplayName: String,
    availableVoicePrompts: List<String> = listOf("Default (US)"),
    isPhononModel: Boolean = true,
    supportsMixedAudio: Boolean = false,
    onDismiss: () -> Unit,
) {
    var options by remember(modelId) {
        mutableStateOf(TtsOptionsPrefs.load(context, modelId))
    }
    val effectiveVoicePrompts = remember(availableVoicePrompts, modelId) {
        val raw = if (availableVoicePrompts.isEmpty() || (availableVoicePrompts.size == 1 && availableVoicePrompts[0].equals("Default (US)", ignoreCase = true))) {
            VoiceNames.findLocalVoices(modelId).ifEmpty { availableVoicePrompts.ifEmpty { listOf("Default (US)") } }
        } else {
            availableVoicePrompts
        }
        VoiceNames.normalizeAndGroup(raw)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF181818),
            border = BorderStroke(1.dp, Color(0xFF333333)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "TTS Options & Rules",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            text = modelDisplayName,
                            fontSize = 12.sp,
                            color = Color(0xFF4DD0A7),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider(color = Color(0xFF2A2A2A))
                Spacer(modifier = Modifier.height(16.dp))

                TtsOptionsContent(
                    options = options,
                    onOptionsChanged = { updated ->
                        options = updated
                        TtsOptionsPrefs.save(context, modelId, updated)
                    },
                    availableVoicePrompts = effectiveVoicePrompts,
                    isPhononModel = isPhononModel,
                    supportsMixedAudio = supportsMixedAudio,
                )

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = {
                        TtsOptionsPrefs.save(context, modelId, options)
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4DD0A7)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Done", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
