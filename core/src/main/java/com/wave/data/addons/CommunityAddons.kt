package com.wave.data.addons

/**
 * Clears built-in admin catalog entries so only user-added custom sources remain.
 */
object CommunityAddons {
    suspend fun refresh(@Suppress("UNUSED_PARAMETER") force: Boolean = false): Boolean {
        AddonStore.syncCommunity(emptyList())
        return true
    }
}
