package com.aihub.core

object ModelTier {
    const val NANO = "NANO"       // ~0.5B parameters (<600MB RAM)
    const val SMALL = "SMALL"     // ~1.5B parameters (~1.2GB RAM)
    const val MEDIUM = "MEDIUM"   // ~3B parameters (~2.2GB RAM)
    const val LARGE = "LARGE"     // ~7B-8B parameters (~5GB+ RAM, Flagships only)

    val ALL = listOf(NANO, SMALL, MEDIUM, LARGE)

    fun rank(tier: String): Int = when (tier.uppercase()) {
        NANO -> 1
        SMALL -> 2
        MEDIUM -> 3
        LARGE -> 4
        else -> 0
    }

    fun satisfies(availableTier: String, requestedMinTier: String): Boolean {
        return rank(availableTier) >= rank(requestedMinTier)
    }
}
