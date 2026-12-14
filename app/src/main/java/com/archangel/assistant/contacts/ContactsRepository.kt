package com.archangel.assistant.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.util.Log
import androidx.core.content.ContextCompat

/** One phone number belonging to a contact. */
data class PhoneNumber(val number: String, val isMobile: Boolean)

/** A person in the address book, with everything the matcher needs to rank them. */
data class Contact(
    val id: Long,
    val displayName: String,
    val numbers: List<PhoneNumber>,
    val isStarred: Boolean,
    val timesContacted: Int,
)

/**
 * A resolved person to act on: a name to say back, and a number to hand to the dialer.
 *
 * [toString] is overridden to redact the number. These end up in `Log.d` lines via
 * `Action`'s generated `toString`, and a debug log that quietly accumulates the user's
 * contacts' phone numbers is not something to retrofit later.
 */
data class ContactTarget(val displayName: String, val phoneNumber: String) {
    override fun toString(): String =
        "ContactTarget($displayName, ***${phoneNumber.takeLast(4)})"
}

/** Everything [ContactMatcher] needs from the address book — an interface so the
 *  matching can be tested against a fake with no Android at all. */
interface ContactsRepository {
    fun hasPermission(): Boolean
    fun getContacts(): List<Contact>
}

/**
 * Reads contacts through [ContactsContract].
 *
 * Results are cached and invalidated by a [ContentObserver], because a parser runs on
 * the main thread once per command and a cursor scan of a large address book every time
 * would be felt. The observer means a newly added contact still works without
 * restarting the service.
 */
class DeviceContactsRepository(private val context: Context) : ContactsRepository {

    @Volatile private var cached: List<Contact>? = null
    private var observer: ContentObserver? = null

    /**
     * Checked on every call, never cached. `READ_CONTACTS` can be revoked from settings
     * while the service is running, and the service does not restart when it happens.
     */
    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    override fun getContacts(): List<Contact> {
        if (!hasPermission()) {
            // Drop any cache read while permission was held, so revoking really does
            // take everything away.
            cached = null
            return emptyList()
        }
        cached?.let { return it }
        val loaded = runCatching { query() }
            .onFailure { Log.e(TAG, "contact query failed", it) }
            .getOrDefault(emptyList())
        cached = loaded
        observeChanges()
        return loaded
    }

    private fun query(): List<Contact> {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.STARRED,
            ContactsContract.CommonDataKinds.Phone.TIMES_CONTACTED,
        )

        // One row per number, so several rows can share a contact id — grouped below.
        val byId = LinkedHashMap<Long, Contact>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null, null
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(projection[0])
            val nameColumn = cursor.getColumnIndexOrThrow(projection[1])
            val numberColumn = cursor.getColumnIndexOrThrow(projection[2])
            val typeColumn = cursor.getColumnIndexOrThrow(projection[3])
            val starredColumn = cursor.getColumnIndexOrThrow(projection[4])
            val timesColumn = cursor.getColumnIndexOrThrow(projection[5])

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val name = cursor.getString(nameColumn) ?: continue
                val number = cursor.getString(numberColumn) ?: continue
                val phone = PhoneNumber(
                    number = number,
                    isMobile = cursor.getInt(typeColumn) ==
                        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                )
                val existing = byId[id]
                byId[id] = existing?.copy(numbers = existing.numbers + phone)
                    ?: Contact(
                        id = id,
                        displayName = name,
                        numbers = listOf(phone),
                        isStarred = cursor.getInt(starredColumn) == 1,
                        timesContacted = cursor.getInt(timesColumn),
                    )
            }
        }
        Log.d(TAG, "loaded ${byId.size} contacts")
        return byId.values.toList()
    }

    private fun observeChanges() {
        if (observer != null) return
        val created = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                cached = null
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, true, created
            )
            observer = created
        }.onFailure { Log.w(TAG, "could not observe contact changes", it) }
    }

    /** Call from the owning service's `onDestroy`. */
    fun release() {
        observer?.let { runCatching { context.contentResolver.unregisterContentObserver(it) } }
        observer = null
        cached = null
    }

    private companion object {
        const val TAG = "ContactsRepository"
    }
}
