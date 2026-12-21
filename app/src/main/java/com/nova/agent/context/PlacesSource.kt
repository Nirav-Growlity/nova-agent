package com.nova.agent.context

import com.nova.agent.settings.SettingsRepository

data class SavedPlace(val name: String, val address: String)

/**
 * Saved places typed in Settings ("Home = 12 MG Road, Bengaluru") plus places the user asked Nova to
 * remember (M6). A Settings place wins over a remembered one with the same name.
 */
class PlacesSource(private val settings: SettingsRepository, private val memory: MemoryStore) {
    /** Everything the tools may resolve a destination against. */
    fun places(): List<SavedPlace> = merge(typed(), memory.places())

    /** Only the Settings list (always in the context block; remembered ones are selected separately). */
    fun typed(): List<SavedPlace> = parse(settings.current.savedPlaces)

    companion object {
        fun merge(typed: List<SavedPlace>, remembered: List<SavedPlace>): List<SavedPlace> =
            typed + remembered.filter { r -> typed.none { Facts.matchKey(it.name) == Facts.matchKey(r.name) } }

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
