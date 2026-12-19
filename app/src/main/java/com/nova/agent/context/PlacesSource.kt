package com.nova.agent.context

import com.nova.agent.settings.SettingsRepository

data class SavedPlace(val name: String, val address: String)

/** Saved places typed in Settings ("Home = 12 MG Road, Bengaluru"). M6 adds learned places. */
class PlacesSource(private val settings: SettingsRepository) {
    fun places(): List<SavedPlace> = parse(settings.current.savedPlaces)

    companion object {
        fun parse(text: String): List<SavedPlace> = text.lines()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val name = line.substring(0, idx).trim()
                val address = line.substring(idx + 1).trim()
                if (name.isEmpty() || address.isEmpty()) null else SavedPlace(name, address)
            }
    }
}
