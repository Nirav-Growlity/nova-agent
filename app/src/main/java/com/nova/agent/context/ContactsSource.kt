package com.nova.agent.context

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import com.nova.agent.core.quietly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PhoneNumber(val number: String, val label: String, val primary: Boolean)

data class Contact(val id: Long, val name: String, val phones: List<PhoneNumber>)

/**
 * Contacts with phone numbers. Names go to Claude (to resolve mishearings, "shooty" -> "Shruti")
 * and bias STT; numbers never leave the phone: tools resolve them here, after Claude picked a name.
 */
class ContactsSource(private val context: Context) {
    @Volatile private var cache: List<Contact> = emptyList()
    @Volatile private var loadedAt = 0L

    fun hasPermission() =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Display names, starred first. */
    suspend fun names(limit: Int = 300): List<String> = contacts().map { it.name }.distinct().take(limit)

    suspend fun contacts(): List<Contact> = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext emptyList()
        if (System.currentTimeMillis() - loadedAt < CACHE_MS && cache.isNotEmpty()) return@withContext cache
        // By contact id: two different people can share a name.
        val byId = LinkedHashMap<Long, Pair<String, MutableList<PhoneNumber>>>()
        quietly {
            context.contentResolver.query(
                Phone.CONTENT_URI,
                arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY),
                null,
                null,
                "${Phone.STARRED} DESC, ${Phone.DISPLAY_NAME_PRIMARY} ASC",
            )?.use { c ->
                while (c.moveToNext() && byId.size < MAX_CONTACTS) {
                    val name = c.getString(1)?.takeUnless(::looksLikeNumber) ?: continue
                    val number = c.getString(2) ?: continue
                    val label = Phone.getTypeLabel(context.resources, c.getInt(3), c.getString(4)).toString()
                    byId.getOrPut(c.getLong(0)) { name to mutableListOf() }.second +=
                        PhoneNumber(number, label, primary = c.getInt(5) != 0)
                }
            }
        }
        cache = byId.map { (id, entry) -> Contact(id, entry.first, entry.second) }
        loadedAt = System.currentTimeMillis()
        cache
    }

    companion object {
        private const val CACHE_MS = 10 * 60_000L
        private const val MAX_CONTACTS = 1000

        /** Unnamed contacts show their number as the name; those must never reach Claude. */
        fun looksLikeNumber(name: String): Boolean = name.count { it.isDigit() } >= 5
    }
}

/** Which of a contact's numbers to use. Pure, unit-tested. */
object PhoneChoice {
    sealed class Result {
        data class Chosen(val phone: PhoneNumber) : Result()
        /** Several different numbers and nothing to pick by: ask which (by label, never digits). */
        data class Several(val labels: List<String>) : Result()
        data object NoNumber : Result()
    }

    fun choose(phones: List<PhoneNumber>, which: String?): Result {
        // The same number is often stored twice ("+91 98450 12345" and "098450 12345").
        val distinct = phones.distinctBy { key(it.number) }
        if (distinct.isEmpty()) return Result.NoNumber
        val labels = numberedLabels(distinct)
        val wanted = which?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (wanted != null) {
            labels.indexOfFirst { it.lowercase() == wanted }.takeIf { it >= 0 }?.let { return Result.Chosen(distinct[it]) }
            val byLabel = distinct.filter { it.label.lowercase().contains(wanted) || wanted.contains(it.label.lowercase()) }
            if (byLabel.size == 1) return Result.Chosen(byLabel.first())
        }
        if (distinct.size == 1) return Result.Chosen(distinct.first())
        distinct.singleOrNull { it.primary }?.let { return Result.Chosen(it) }
        return Result.Several(labels)
    }

    /** "Mobile", "Mobile" -> "Mobile 1", "Mobile 2", so the user can pick one by label. */
    fun numberedLabels(phones: List<PhoneNumber>): List<String> {
        val counts = phones.groupingBy { it.label }.eachCount()
        val seen = HashMap<String, Int>()
        return phones.map { phone ->
            if (counts.getValue(phone.label) == 1) phone.label
            else "${phone.label} ${seen.merge(phone.label, 1, Int::plus)}"
        }
    }

    /** Last 10 digits: enough to tell numbers apart, ignoring +91 / 0 prefixes and spacing. */
    fun key(number: String): String = number.filter { it.isDigit() }.takeLast(10)
}
