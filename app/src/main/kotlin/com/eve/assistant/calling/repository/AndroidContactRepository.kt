package com.eve.assistant.calling.repository

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactNumber
import com.eve.assistant.calling.model.ContactSearchResult

class AndroidContactRepository(
    private val context: Context
) : ContactRepository {

    override fun hasPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun searchByName(query: String): ContactSearchResult {
        if (!hasPermission()) {
            return ContactSearchResult.PermissionDenied
        }

        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return ContactSearchResult.NoMatch
        }

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI
        )

        // Case-insensitive match on display name
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} LIKE ?"
        val selectionArgs = arrayOf("%$trimmed%")
        val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} ASC"

        val contactsMap = LinkedHashMap<String, MutableContactHolder>()

        try {
            val cursor: Cursor? = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )

            cursor?.use { c ->
                val idIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val lookupIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY)
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)
                val numberIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val typeIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                val labelIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
                val photoIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)

                while (c.moveToNext()) {
                    val contactId = if (idIdx >= 0) c.getString(idIdx) ?: "" else ""
                    val lookupKey = if (lookupIdx >= 0) c.getString(lookupIdx) ?: "" else ""
                    val displayName = if (nameIdx >= 0) c.getString(nameIdx) ?: "" else ""
                    val rawNumber = if (numberIdx >= 0) c.getString(numberIdx) ?: "" else ""
                    val type = if (typeIdx >= 0) c.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    val customLabel = if (labelIdx >= 0) c.getString(labelIdx) ?: "" else ""
                    val photoUri = if (photoIdx >= 0) c.getString(photoIdx) else null

                    if (displayName.isBlank() || rawNumber.isBlank()) continue

                    val typeLabel = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                        context.resources,
                        type,
                        customLabel
                    ).toString()

                    val holder = contactsMap.getOrPut(contactId) {
                        MutableContactHolder(
                            id = contactId,
                            lookupKey = lookupKey,
                            displayName = displayName,
                            photoUri = photoUri
                        )
                    }

                    // Avoid duplicate numbers for same contact
                    val clean = rawNumber.replace(Regex("""[^\d+]"""), "")
                    if (holder.numbers.none { it.cleanNumber == clean }) {
                        holder.numbers.add(ContactNumber(number = rawNumber.trim(), typeLabel = typeLabel))
                    }
                }
            }
        } catch (e: Exception) {
            return ContactSearchResult.NoMatch
        }

        if (contactsMap.isEmpty()) {
            return ContactSearchResult.NoMatch
        }

        val allMatchedContacts = contactsMap.values.map { it.toContactEntry() }

        // Check if there is an exact case-insensitive match on the display name
        val exactMatches = allMatchedContacts.filter { it.displayName.equals(trimmed, ignoreCase = true) }
        val contactsToEvaluate = if (exactMatches.isNotEmpty()) exactMatches else allMatchedContacts

        return when {
            contactsToEvaluate.size == 1 -> {
                val contact = contactsToEvaluate.first()
                if (contact.numbers.size == 1) {
                    ContactSearchResult.SingleMatch(contact, contact.numbers.first())
                } else {
                    ContactSearchResult.MultipleNumbers(contact, contact.numbers)
                }
            }
            else -> {
                ContactSearchResult.MultipleContacts(contactsToEvaluate)
            }
        }
    }

    override fun getAllContacts(limit: Int): List<ContactEntry> {
        if (!hasPermission()) return emptyList()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI
        )

        val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} ASC"
        val contactsMap = LinkedHashMap<String, MutableContactHolder>()

        try {
            val cursor: Cursor? = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )

            cursor?.use { c ->
                val idIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val lookupIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY)
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)
                val numberIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val typeIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                val labelIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
                val photoIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)

                while (c.moveToNext()) {
                    if (contactsMap.size >= limit && !contactsMap.containsKey(c.getString(idIdx))) {
                        break
                    }
                    val contactId = if (idIdx >= 0) c.getString(idIdx) ?: "" else ""
                    val lookupKey = if (lookupIdx >= 0) c.getString(lookupIdx) ?: "" else ""
                    val displayName = if (nameIdx >= 0) c.getString(nameIdx) ?: "" else ""
                    val rawNumber = if (numberIdx >= 0) c.getString(numberIdx) ?: "" else ""
                    val type = if (typeIdx >= 0) c.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    val customLabel = if (labelIdx >= 0) c.getString(labelIdx) ?: "" else ""
                    val photoUri = if (photoIdx >= 0) c.getString(photoIdx) else null

                    if (displayName.isBlank() || rawNumber.isBlank()) continue

                    val typeLabel = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                        context.resources,
                        type,
                        customLabel
                    ).toString()

                    val holder = contactsMap.getOrPut(contactId) {
                        MutableContactHolder(
                            id = contactId,
                            lookupKey = lookupKey,
                            displayName = displayName,
                            photoUri = photoUri
                        )
                    }

                    val clean = rawNumber.replace(Regex("""[^\d+]"""), "")
                    if (holder.numbers.none { it.cleanNumber == clean }) {
                        holder.numbers.add(ContactNumber(number = rawNumber.trim(), typeLabel = typeLabel))
                    }
                }
            }
        } catch (e: Exception) {
            return emptyList()
        }

        return contactsMap.values.map { it.toContactEntry() }
    }

    override fun getContactByNumber(phoneNumber: String): ContactEntry? {
        if (!hasPermission()) return null

        val cleanQuery = phoneNumber.replace(Regex("""[^\d+]"""), "")
        if (cleanQuery.isBlank()) return null

        val uri = android.net.Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            android.net.Uri.encode(cleanQuery)
        )

        val projection = arrayOf(
            ContactsContract.PhoneLookup._ID,
            ContactsContract.PhoneLookup.LOOKUP_KEY,
            ContactsContract.PhoneLookup.DISPLAY_NAME,
            ContactsContract.PhoneLookup.NUMBER,
            ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI
        )

        try {
            val cursor: Cursor? = context.contentResolver.query(uri, projection, null, null, null)
            cursor?.use { c ->
                if (c.moveToFirst()) {
                    val idIdx = c.getColumnIndex(ContactsContract.PhoneLookup._ID)
                    val lookupIdx = c.getColumnIndex(ContactsContract.PhoneLookup.LOOKUP_KEY)
                    val nameIdx = c.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                    val numberIdx = c.getColumnIndex(ContactsContract.PhoneLookup.NUMBER)
                    val photoIdx = c.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI)

                    val contactId = if (idIdx >= 0) c.getString(idIdx) ?: "" else ""
                    val lookupKey = if (lookupIdx >= 0) c.getString(lookupIdx) ?: "" else ""
                    val displayName = if (nameIdx >= 0) c.getString(nameIdx) ?: "" else ""
                    val rawNumber = if (numberIdx >= 0) c.getString(numberIdx) ?: "" else cleanQuery
                    val photoUri = if (photoIdx >= 0) c.getString(photoIdx) else null

                    return ContactEntry(
                        id = contactId,
                        lookupKey = lookupKey,
                        displayName = displayName,
                        numbers = listOf(ContactNumber(number = rawNumber, typeLabel = "Default")),
                        photoUri = photoUri
                    )
                }
            }
        } catch (e: Exception) {
            return null
        }
        return null
    }

    private class MutableContactHolder(
        val id: String,
        val lookupKey: String,
        val displayName: String,
        val photoUri: String?,
        val numbers: MutableList<ContactNumber> = mutableListOf()
    ) {
        fun toContactEntry() = ContactEntry(
            id = id,
            lookupKey = lookupKey,
            displayName = displayName,
            numbers = numbers.toList(),
            photoUri = photoUri
        )
    }
}
