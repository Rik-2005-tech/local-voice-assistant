package com.assistant.personal

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.ContactsContract
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import java.io.File

data class StorageFileItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

class PhoneSyncRepository(private val context: Context) {

    fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun hasAllFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE) &&
                hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

    fun buildAllFilesAccessIntent(): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } catch (_: Exception) {
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun getStorageRoot(): File = Environment.getExternalStorageDirectory()

    fun listStorageFiles(dir: File = getStorageRoot()): List<StorageFileItem> {
        if (!hasAllFilesAccess() || !dir.exists() || !dir.isDirectory) return emptyList()
        return (dir.listFiles() ?: emptyArray())
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            .map {
                StorageFileItem(
                    name = it.name,
                    path = it.absolutePath,
                    isDirectory = it.isDirectory,
                    sizeBytes = if (it.isFile) it.length() else 0L
                )
            }
    }

    fun searchStorageFiles(query: String, limit: Int = 60): List<StorageFileItem> {
        if (!hasAllFilesAccess() || query.isBlank()) return emptyList()
        val q = query.trim().lowercase()
        val results = mutableListOf<StorageFileItem>()
        val root = getStorageRoot()
        root.walkTopDown()
            .onEnter { !it.name.startsWith(".") && it.name != "Android" }
            .forEach { file ->
                if (results.size >= limit) return results
                if (file != root && file.name.lowercase().contains(q)) {
                    results.add(
                        StorageFileItem(
                            name = file.name,
                            path = file.absolutePath,
                            isDirectory = file.isDirectory,
                            sizeBytes = if (file.isFile) file.length() else 0L
                        )
                    )
                }
            }
        return results
    }

    fun readStorageFile(filePath: String, maxChars: Int = 8000): String {
        if (!hasAllFilesAccess()) return "Storage permission is required."
        val file = File(filePath)
        if (!file.exists() || !file.isFile) return "File not found: $filePath"
        return file.readText().take(maxChars)
    }

    fun writeStorageFile(fileNameOrPath: String, content: String): File? {
        if (!hasAllFilesAccess()) return null
        val target = if (fileNameOrPath.startsWith("/")) {
            File(fileNameOrPath)
        } else {
            File(File(getStorageRoot(), "Documents"), fileNameOrPath)
        }
        target.parentFile?.mkdirs()
        target.writeText(content)
        return target
    }

    fun deleteStorageFile(filePath: String): Boolean {
        if (!hasAllFilesAccess()) return false
        val target = File(filePath)
        return target.exists() && target.deleteRecursively()
    }

    private fun phoneTail(phone: String): String {
        val digits = phone.filter { it.isDigit() }
        return if (digits.length >= 10) digits.takeLast(10) else digits
    }

    fun syncContacts(limit: Int = 300): List<ContactItem> {
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return emptyList()

        val emailMap = mutableMapOf<String, String>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Email.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                ContactsContract.CommonDataKinds.Email.ADDRESS
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
            val mailIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS)
            while (cursor.moveToNext()) {
                val cid = cursor.getString(idIdx) ?: continue
                val mail = cursor.getString(mailIdx) ?: continue
                emailMap.putIfAbsent(cid, mail)
            }
        }

        val contacts = mutableListOf<ContactItem>()
        val seenIds = mutableSetOf<String>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
            val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext() && contacts.size < limit) {
                val cid = cursor.getString(idIdx) ?: continue
                if (!seenIds.add(cid)) continue
                val name = cursor.getString(nameIdx) ?: "Unknown"
                val phone = cursor.getString(numIdx) ?: ""
                contacts.add(
                    ContactItem(
                        id = cid,
                        name = name,
                        phone = phone,
                        email = emailMap[cid].orEmpty()
                    )
                )
            }
        }
        return contacts
    }

    fun syncMessages(contacts: List<ContactItem>, limit: Int = 50): List<ScoredSms> {
        if (!hasPermission(Manifest.permission.READ_SMS)) return emptyList()

        val contactByTail = contacts
            .filter { phoneTail(it.phone).length >= 7 }
            .associateBy { phoneTail(it.phone) }
        val vipSet = contacts.filter { it.isVip }.map { it.name }.toSet()

        val scoredList = mutableListOf<ScoredSms>()
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.DATE,
                Telephony.Sms.BODY,
                Telephony.Sms.READ
            ),
            null,
            null,
            "${Telephony.Sms.DATE} DESC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
            val addrIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val dateIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val bodyIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val readIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.READ)

            while (cursor.moveToNext() && scoredList.size < limit) {
                val id = cursor.getString(idIdx) ?: continue
                val addr = cursor.getString(addrIdx) ?: "Unknown"
                val dateMs = cursor.getLong(dateIdx)
                val body = cursor.getString(bodyIdx) ?: ""
                val isUnread = cursor.getInt(readIdx) == 0

                val matchedContact = contactByTail[phoneTail(addr)]
                val senderDisplay = matchedContact?.let { "${it.name} ($addr)" } ?: addr

                val sms = SmsItem(
                    id = id,
                    address = addr,
                    senderName = senderDisplay,
                    timestampMillis = dateMs,
                    body = body,
                    isUnread = isUnread
                )
                scoredList.add(ImportanceScorer.scoreSms(sms, vipSet))
            }
        }
        return scoredList.sortedByDescending { it.score }
    }

    fun savePhoneContact(name: String, phone: String, email: String): Boolean {
        if (!hasPermission(Manifest.permission.WRITE_CONTACTS)) return false
        val ops = ArrayList<ContentProviderOperation>()
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build()
        )
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                .build()
        )
        if (phone.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    .build()
            )
        }
        if (email.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email)
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_HOME)
                    .build()
            )
        }
        context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        return true
    }

    fun placeCall(phone: String): Boolean {
        val cleaned = phone.trim()
        if (cleaned.isEmpty()) return false
        val action = if (hasPermission(Manifest.permission.CALL_PHONE)) {
            Intent.ACTION_CALL
        } else {
            Intent.ACTION_DIAL
        }
        val intent = Intent(action, Uri.parse("tel:$cleaned")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }

    fun sendSms(phone: String, body: String): Boolean {
        if (!hasPermission(Manifest.permission.SEND_SMS) || phone.isBlank() || body.isBlank()) {
            return false
        }
        val smsManager = context.getSystemService(SmsManager::class.java) ?: return false
        val parts = smsManager.divideMessage(body)
        if (parts.size > 1) {
            smsManager.sendMultipartTextMessage(phone, null, parts, null, null)
        } else {
            smsManager.sendTextMessage(phone, null, body, null, null)
        }
        return true
    }

    fun launchEmailIntent(toEmail: String, subject: String, body: String) {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            putExtra(Intent.EXTRA_EMAIL, arrayOf(toEmail))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
