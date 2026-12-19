package com.nova.agent.context

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import com.nova.agent.core.quietly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Contact display names, used to resolve mishearings ("shooty" -> "Shruti") and to bias STT. */
class ContactsSource(private val context: Context) {
    @Volatile private var cache: List<String> = emptyList()
    @Volatile private var loadedAt = 0L

    fun hasPermission() =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    suspend fun names(limit: Int = 300): List<String> = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext emptyList()
        if (System.currentTimeMillis() - loadedAt < CACHE_MS && cache.isNotEmpty()) return@withContext cache.take(limit)
        val names = mutableListOf<String>()
        quietly {
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                "${ContactsContract.Contacts.HAS_PHONE_NUMBER} = 1",
                null,
                "${ContactsContract.Contacts.STARRED} DESC, ${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC",
            )?.use { c ->
                while (c.moveToNext() && names.size < 1000) c.getString(0)?.let(names::add)
            }
        }
        cache = names.distinct()
        loadedAt = System.currentTimeMillis()
        cache.take(limit)
    }

    private companion object { const val CACHE_MS = 10 * 60_000L }
}
