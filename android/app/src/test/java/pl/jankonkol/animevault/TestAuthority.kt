package pl.jankonkol.animevault

// Build malformed origins structurally. User info is synthetic, never a credential.
internal fun testAuthority(info: String, host: String): String =
    java.net.URI("https", info, host, -1, null, null, null).rawAuthority
