package org.bindx.runtime.common.ui.markdown

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Display setting controlling whether code blocks and canvas cards use dark, light,
 * or match the active chat background theme (`SPOKE-28.3`, `SPOKE-28.4`).
 */
enum class CodeBlockThemeMode(val id: String, val label: String) {
    DARK("dark", "Dark"),
    LIGHT("light", "Light"),
    BACKGROUND("background", "Background"),
    ;

    companion object {
        fun fromId(raw: String?): CodeBlockThemeMode =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: BACKGROUND
    }
}

/** Whether code blocks and canvas cards should currently render in dark mode. */
val LocalCodeBlockDarkTheme = compositionLocalOf { true }

/** Resolved surface, border, text, and diff colors for code blocks and canvas cards. */
data class CodeBlockPalette(
    val isDark: Boolean,
    val cardBg: Color,
    val headerBg: Color,
    val border: Color,
    val titleText: Color,
    val accent: Color,
    val mutedText: Color,
    val codeText: Color,
    val selectedTabBg: Color,
    val diffAddBg: Color,
    val diffAddFg: Color,
    val diffDelBg: Color,
    val diffDelFg: Color,
    val diffHunkBg: Color,
    val diffHunkFg: Color,
    val diffContextFg: Color,
) {
    companion object {
        val Dark = CodeBlockPalette(
            isDark = true,
            cardBg = Color(0xFF14181D),
            headerBg = Color(0xFF1B232A),
            border = Color(0xFF2C3E4A),
            titleText = Color(0xFF9E9E9E),
            accent = Color(0xFF80D8FF),
            mutedText = Color(0xFF90A4AE),
            codeText = Color(0xFFECEFF1),
            selectedTabBg = Color(0xFF263B4D),
            diffAddBg = Color(0x222EA043),
            diffAddFg = Color(0xFF7EE787),
            diffDelBg = Color(0x22F85149),
            diffDelFg = Color(0xFFFFA198),
            diffHunkBg = Color(0x221F6FEB),
            diffHunkFg = Color(0xFF79C0FF),
            diffContextFg = Color(0xFFCFD8DC),
        )

        val Light = CodeBlockPalette(
            isDark = false,
            cardBg = Color(0xFFF6F8FA),
            headerBg = Color(0xFFEAEFF5),
            border = Color(0xFFD0D7DE),
            titleText = Color(0xFF57606A),
            accent = Color(0xFF0969DA),
            mutedText = Color(0xFF57606A),
            codeText = Color(0xFF1F2328),
            selectedTabBg = Color(0xFFDDF4FF),
            diffAddBg = Color(0x332DA44E),
            diffAddFg = Color(0xFF116329),
            diffDelBg = Color(0x33CF222E),
            diffDelFg = Color(0xFF82071E),
            diffHunkBg = Color(0x260969DA),
            diffHunkFg = Color(0xFF0550AE),
            diffContextFg = Color(0xFF24292F),
        )

        fun forDark(dark: Boolean): CodeBlockPalette = if (dark) Dark else Light
    }
}
