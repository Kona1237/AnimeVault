package pl.jankonkol.animevault.ui

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import pl.jankonkol.animevault.data.*

internal val LocalImportedWeights = staticCompositionLocalOf<Map<String,Int>?> { null }

// Imported defaults live in the atomic vault snapshot. Subsequent choices override them.
internal fun weightKey(defaults: Map<String,Int>?) = if (defaults==null) "weights" else "imported_weights"
internal fun languageKey(defaults: String?) = if (defaults==null) "title_language" else "imported_language"

internal fun exportProfile(ctx: Context, repository: LocalVaultRepository): ByteArray {
    val profile = repository.views.value
    val discovery = ctx.getSharedPreferences("discovery",Context.MODE_PRIVATE)
    val appearance = ctx.getSharedPreferences("appearance",Context.MODE_PRIVATE)
    val weights = discovery.getString(weightKey(profile.importedWeights),null)?.let(::readWeights)
        ?: profile.importedWeights.orEmpty()
    val language = appearance.getString(languageKey(profile.importedLanguage), profile.importedLanguage)
    return repository.exportWithPreferences(weights, language ?: TitleLanguage.ENGLISH.name)
}

internal fun writeDocument(resolver: ContentResolver, uri: Uri, sealed: ByteArray) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    checkNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(sealed) }
}

internal fun readDocument(resolver: ContentResolver, uri: Uri, password: CharArray): PortableLibrary.Preview {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    return checkNotNull(resolver.openInputStream(uri)).use { EncryptedPortable.open(it,password) }
}
