package pl.jankonkol.animevault.data

import android.content.SharedPreferences
import androidx.core.content.edit

internal class SeasonSelectionStore(private val preferences: SharedPreferences) {
    fun load(): SeasonPeriod? {
        val year = preferences.getInt("year", -1)
        if (year !in 0..9999) return null
        val season = preferences.getString("season", null)
        return SeasonPeriod(year.takeIf { it > 0 }, AnimeSeason.entries.firstOrNull { it.name == season })
    }

    fun save(selection: SeasonPeriod) {
        preferences.edit {
            putInt("year", selection.year ?: 0)
            putString("season", selection.season?.name)
        }
    }
}
