package org.bindx.chat.routing

import org.bindx.chat.tools.SpokeSkill

data class SlashSuggestion(
    val command: String,
    val title: String,
    val subtitle: String,
    val insertText: String,
    val isSkill: Boolean = false,
)

/**
 * Leading `/` autocomplete catalog (`IMG-02.3.2`), combining image-gen slash commands
 * with the user's installed/enabled [SpokeSkill] entries.
 */
object SlashCommandCatalog {
    private val BUILTIN_COMMANDS = listOf(
        SlashSuggestion(
            command = "/image",
            title = "/image <prompt>",
            subtitle = "Generate an image (supports --steps, --cfg, --seed, --neg)",
            insertText = "/image ",
        ),
        SlashSuggestion(
            command = "/draw",
            title = "/draw <prompt>",
            subtitle = "Alias for /image text-to-image generation",
            insertText = "/draw ",
        ),
        SlashSuggestion(
            command = "/image --help",
            title = "/image --help",
            subtitle = "Show supported image flags, aliases, and defaults",
            insertText = "/image --help",
        ),
    )

    fun suggestionsFor(
        input: String,
        skills: List<SpokeSkill> = emptyList(),
    ): List<SlashSuggestion> {
        val trimmedStart = input.trimStart()
        if (!trimmedStart.startsWith("/") || trimmedStart.contains('\n')) return emptyList()

        // Once the user has moved past the command token (unless typing `/image --h...`), hide popup.
        val hasSpace = trimmedStart.contains(' ')
        val lower = trimmedStart.lowercase()
        if (hasSpace && !"/image --help".startsWith(lower)) return emptyList()

        val skillEntries = skills
            .filter { it.enabled && it.functionName.isNotBlank() }
            .map { skill ->
                val cmd = "/${skill.functionName}"
                SlashSuggestion(
                    command = cmd,
                    title = "${skill.name} ($cmd)",
                    subtitle = skill.description.ifBlank { "Run ${skill.name} skill" },
                    insertText = "Use ${skill.name} (${skill.functionName}): ",
                    isSkill = true,
                )
            }

        val all = BUILTIN_COMMANDS + skillEntries
        if (lower == "/") return all
        return all.filter {
            it.command.lowercase().startsWith(lower) ||
                it.title.lowercase().contains(lower.removePrefix("/"))
        }
    }
}
