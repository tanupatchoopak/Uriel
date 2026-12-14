package com.archangel.assistant.contacts

/**
 * In-memory [ContactsRepository], so [ContactMatcher] can be tested as plain JVM code
 * with no `ContentResolver` and no device.
 *
 * Shared between test classes for the same reason as `FakeAppsRepository`: two copies
 * of "what the address book looks like" would drift, and the matching rules are the
 * part of this app where a silent disagreement matters most.
 */
internal class FakeContactsRepository(
    private val contacts: List<Contact>,
    private val permitted: Boolean = true,
) : ContactsRepository {
    override fun hasPermission(): Boolean = permitted
    override fun getContacts(): List<Contact> = if (permitted) contacts else emptyList()
}

/** Builds a contact with sensible defaults, so tests state only what they care about. */
internal fun contact(
    name: String,
    number: String = "0810000000",
    id: Long = name.hashCode().toLong(),
    isMobile: Boolean = true,
    isStarred: Boolean = false,
    timesContacted: Int = 0,
    extraNumbers: List<PhoneNumber> = emptyList(),
) = Contact(
    id = id,
    displayName = name,
    numbers = listOf(PhoneNumber(number, isMobile)) + extraNumbers,
    isStarred = isStarred,
    timesContacted = timesContacted,
)
