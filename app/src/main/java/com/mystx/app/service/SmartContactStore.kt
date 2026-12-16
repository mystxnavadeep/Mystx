package com.mystx.app.service

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/** Explicit user-confirmed local Contacts Provider writes, shared by Lens and !numsave. */
internal object SmartContactStore {
    enum class Result { SAVED, EXISTS, PERMISSION_REQUIRED, INVALID, FAILED }

    val permissions = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    fun hasPermission(context: Context): Boolean = permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    @Synchronized
    fun save(context: Context, name: String, rawPhone: String): Result {
        val phone = SmartTextClassifier.normalizePhone(rawPhone) ?: return Result.INVALID
        val displayName = name.trim().takeIf { it.isNotBlank() && it.length <= 120 && it.none(Char::isISOControl) }
            ?: return Result.INVALID
        if (!hasPermission(context)) return Result.PERMISSION_REQUIRED
        return try {
            val lookup = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phone))
            val cursor = context.contentResolver.query(lookup, arrayOf(ContactsContract.PhoneLookup._ID), null, null, null)
                ?: return Result.FAILED
            cursor.use { if (it.moveToFirst()) return Result.EXISTS }
            val ops = arrayListOf(
                ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .build(),
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, displayName)
                    .build(),
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    .build()
            )
            val results = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            if (results.size == 3 && results[0].uri != null) Result.SAVED else Result.FAILED
        } catch (_: SecurityException) {
            Result.PERMISSION_REQUIRED
        } catch (_: Exception) {
            Result.FAILED
        }
    }
}
