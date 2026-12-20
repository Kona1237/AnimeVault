package pl.jankonkol.animevault.data

// Only the exact deployment origin embedded in this signed build may move.
// Never accept migration destinations from network responses or redirects.
internal fun migratedHubUrl(stored: String, legacyOrigin: String, secureHost: String): String {
    if (legacyOrigin.isBlank() || stored.removeSuffix("/") != "http://$legacyOrigin") return stored
    if (!Regex("[a-z0-9-]+(?:[.][a-z0-9-]+)+[.]ts[.]net").matches(secureHost)) return stored
    return "https://$secureHost"
}
