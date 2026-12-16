package org.bindx.chat.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlin.random.Random

@Immutable
data class ChatTheme(
    val id: String,
    val name: String,
    val isDark: Boolean,
    val topColor: Color,
    val midColor: Color? = null,
    val bottomColor: Color,
    val glowColor: Color,
    val glowAlpha: Float = 0.45f,
)

fun ChatTheme.effectiveMidColor(): Color = midColor ?: lerp(topColor, bottomColor, 0.5f)

object ChatThemes {
    val Daybreak = ChatTheme(
        id = "daybreak",
        name = "Daybreak",
        isDark = false,
        topColor = Color(0xFFC5D8EC),
        midColor = null,
        bottomColor = Color(0xFFECEEF1),
        glowColor = Color(0xFFF7EBD6),
    )

    val Overcast = ChatTheme(
        id = "overcast",
        name = "Overcast",
        isDark = false,
        topColor = Color(0xFFC9D2DC),
        midColor = null,
        bottomColor = Color(0xFFECEDF0),
        glowColor = Color(0xFFF2EAE0),
    )

    val Obsidian = ChatTheme(
        id = "obsidian",
        name = "Obsidian",
        isDark = true,
        topColor = Color(0xFF141720),
        midColor = null,
        bottomColor = Color(0xFF5A6270),
        glowColor = Color(0xFF3A4454),
    )

    val Sandstone = ChatTheme(
        id = "sandstone",
        name = "Sandstone",
        isDark = false,
        topColor = Color(0xFFF0D5C2),
        midColor = null,
        bottomColor = Color(0xFFE2DCD6),
        glowColor = Color(0xFFFBE2D2),
    )

    val Lichen = ChatTheme(
        id = "lichen",
        name = "Lichen",
        isDark = false,
        topColor = Color(0xFFD4D8CC),
        midColor = null,
        bottomColor = Color(0xFFE4E2DC),
        glowColor = Color(0xFFECEAD9),
    )

    val Marigold = ChatTheme(
        id = "marigold",
        name = "Marigold",
        isDark = false,
        topColor = Color(0xFFF2E2B6),
        midColor = null,
        bottomColor = Color(0xFFF0E8DA),
        glowColor = Color(0xFFF9D98C),
    )

    val Fjord = ChatTheme(
        id = "fjord",
        name = "Fjord",
        isDark = false,
        topColor = Color(0xFFC2CED9),
        midColor = null,
        bottomColor = Color(0xFFE3E8EC),
        glowColor = Color(0xFFF4F6F8),
    )

    val Wisteria = ChatTheme(
        id = "wisteria",
        name = "Wisteria",
        isDark = false,
        topColor = Color(0xFFD6CEE3),
        midColor = null,
        bottomColor = Color(0xFFECEAF0),
        glowColor = Color(0xFFF6E4EA),
    )

    val Studio = ChatTheme(
        id = "studio",
        name = "Studio",
        isDark = false,
        topColor = Color(0xFFA9B9DF),
        midColor = Color(0xFFF1ECE1),
        bottomColor = Color(0xFFE6CE8E),
        glowColor = Color(0xFFF7F2E6),
    )

    val Mahogany = ChatTheme(
        id = "mahogany",
        name = "Mahogany",
        isDark = true,
        topColor = Color(0xFF21171A),
        midColor = null,
        bottomColor = Color(0xFF6B5855),
        glowColor = Color(0xFF542C2E),
    )

    val Abyss = ChatTheme(
        id = "abyss",
        name = "Abyss",
        isDark = true,
        topColor = Color(0xFF0E1118),
        midColor = null,
        bottomColor = Color(0xFF525866),
        glowColor = Color(0xFF2A3344),
    )

    val all: List<ChatTheme> = listOf(
        Daybreak,
        Overcast,
        Obsidian,
        Sandstone,
        Lichen,
        Marigold,
        Fjord,
        Wisteria,
        Studio,
        Mahogany,
        Abyss,
    )

    private val byIdMap: Map<String, ChatTheme> = all.associateBy { it.id }

    fun byId(id: String?): ChatTheme? = if (id.isNullOrBlank()) null else byIdMap[id]

    fun defaultForSystem(isSystemDark: Boolean): ChatTheme = if (isSystemDark) Abyss else Daybreak

    fun resolve(savedId: String?, isSystemDark: Boolean): ChatTheme =
        byId(savedId) ?: defaultForSystem(isSystemDark)

    fun shuffle(current: ChatTheme, random: Random = Random.Default): ChatTheme {
        val candidates = all.filter { it.id != current.id }
        if (candidates.isEmpty()) return current
        return candidates[random.nextInt(candidates.size)]
    }
}
