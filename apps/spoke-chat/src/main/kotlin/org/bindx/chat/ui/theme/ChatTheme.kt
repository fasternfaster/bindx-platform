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

    val Linen = ChatTheme(
        id = "linen",
        name = "Linen",
        isDark = false,
        topColor = Color(0xFFE8DFCE),
        midColor = null,
        bottomColor = Color(0xFFF6F2EA),
        glowColor = Color(0xFFFDF5E6),
    )

    val Seafoam = ChatTheme(
        id = "seafoam",
        name = "Seafoam",
        isDark = false,
        topColor = Color(0xFFC4DFDC),
        midColor = null,
        bottomColor = Color(0xFFEBF2F1),
        glowColor = Color(0xFFE3F5EE),
    )

    val Rosewater = ChatTheme(
        id = "rosewater",
        name = "Rosewater",
        isDark = false,
        topColor = Color(0xFFEAD4DA),
        midColor = null,
        bottomColor = Color(0xFFF4EEF0),
        glowColor = Color(0xFFFCE8E2),
    )

    val Terracotta = ChatTheme(
        id = "terracotta",
        name = "Terracotta",
        isDark = false,
        topColor = Color(0xFFE3B8A2),
        midColor = Color(0xFFF0DFD3),
        bottomColor = Color(0xFFF4EDE6),
        glowColor = Color(0xFFFBDAC5),
    )

    val Glacier = ChatTheme(
        id = "glacier",
        name = "Glacier",
        isDark = false,
        topColor = Color(0xFFBCD5EA),
        midColor = null,
        bottomColor = Color(0xFFF0F5FA),
        glowColor = Color(0xFFE8F4FF),
    )

    val Pine = ChatTheme(
        id = "pine",
        name = "Pine",
        isDark = true,
        topColor = Color(0xFF0E1713),
        midColor = null,
        bottomColor = Color(0xFF334A3E),
        glowColor = Color(0xFF244336),
    )

    val Nebula = ChatTheme(
        id = "nebula",
        name = "Nebula",
        isDark = true,
        topColor = Color(0xFF0B0F1E),
        midColor = Color(0xFF1A1B38),
        bottomColor = Color(0xFF3D3560),
        glowColor = Color(0xFF42306B),
    )

    val Ember = ChatTheme(
        id = "ember",
        name = "Ember",
        isDark = true,
        topColor = Color(0xFF141210),
        midColor = null,
        bottomColor = Color(0xFF4F3E30),
        glowColor = Color(0xFF5C3A21),
    )

    val Trench = ChatTheme(
        id = "trench",
        name = "Trench",
        isDark = true,
        topColor = Color(0xFF091524),
        midColor = null,
        bottomColor = Color(0xFF23455C),
        glowColor = Color(0xFF1B4D63),
    )

    val Plum = ChatTheme(
        id = "plum",
        name = "Plum",
        isDark = true,
        topColor = Color(0xFF18101E),
        midColor = null,
        bottomColor = Color(0xFF4B3854),
        glowColor = Color(0xFF532B59),
    )

    val Solstice = ChatTheme(
        id = "solstice",
        name = "Solstice",
        isDark = true,
        topColor = Color(0xFF151830),
        midColor = Color(0xFF392B47),
        bottomColor = Color(0xFF694435),
        glowColor = Color(0xFF8C5638),
    )

    val Borealis = ChatTheme(
        id = "borealis",
        name = "Borealis",
        isDark = true,
        topColor = Color(0xFF18112B),
        midColor = Color(0xFF1A2844),
        bottomColor = Color(0xFF1E5758),
        glowColor = Color(0xFF287570),
    )

    val Twilight = ChatTheme(
        id = "twilight",
        name = "Twilight",
        isDark = true,
        topColor = Color(0xFF1C1024),
        midColor = Color(0xFF47253B),
        bottomColor = Color(0xFF6B4736),
        glowColor = Color(0xFF7D3C54),
    )

    val Horizon = ChatTheme(
        id = "horizon",
        name = "Horizon",
        isDark = false,
        topColor = Color(0xFFB3C7E6),
        midColor = Color(0xFFE4DCEB),
        bottomColor = Color(0xFFF5D5BE),
        glowColor = Color(0xFFFDE6D2),
    )

    val Meadow = ChatTheme(
        id = "meadow",
        name = "Meadow",
        isDark = false,
        topColor = Color(0xFFC2DDD1),
        midColor = Color(0xFFF1EFE7),
        bottomColor = Color(0xFFEBCCD4),
        glowColor = Color(0xFFF9E6EC),
    )

    val Citrine = ChatTheme(
        id = "citrine",
        name = "Citrine",
        isDark = false,
        topColor = Color(0xFFB6D8D8),
        midColor = Color(0xFFF2EFE4),
        bottomColor = Color(0xFFECD59B),
        glowColor = Color(0xFFFBF0CC),
    )

    val all: List<ChatTheme> = listOf(
        // Dark themes (darkest to warmest/lightest)
        Abyss,
        Obsidian,
        Trench,
        Pine,
        Nebula,
        Borealis,
        Plum,
        Ember,
        Solstice,
        Twilight,
        Mahogany,
        // Light themes (richest to airiest)
        Studio,
        Fjord,
        Glacier,
        Horizon,
        Daybreak,
        Overcast,
        Meadow,
        Seafoam,
        Citrine,
        Lichen,
        Wisteria,
        Terracotta,
        Sandstone,
        Marigold,
        Rosewater,
        Linen,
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
