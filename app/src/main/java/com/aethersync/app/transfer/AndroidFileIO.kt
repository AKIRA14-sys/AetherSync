package com.aethersync.app.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import android.Manifest
import android.content.pm.PackageManager
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Reads an outgoing file from a content URI (SAF / picker). */
class ContentUriSource(
    private val context: Context,
    private val uri: Uri,
    override val name: String,
    override val mime: String
) : FileSource {
    override fun open(): InputStream =
        context.contentResolver.openInputStream(uri)
            ?: throw IOException("cannot open $name")
}

/**
 * Incoming file storage:
 *  - bytes accumulate in an app-private part file (enables resume and
 *    guarantees incomplete files never appear as finished downloads)
 *  - on completion the file is published to Download/SwipeDrop via
 *    MediaStore (Android 10+) or the public Downloads folder (Android 8-9,
 *    falling back to app-specific storage when permission is missing)
 *  - duplicate names get " (1)", " (2)" … suffixes
 */
class AndroidIncomingSink(
    private val context: Context,
    private val file: OfferedFile
) : IncomingSink {

    override val partFile: File =
        File(incomingDir(context), sanitize(file.fileId) + ".part")

    override fun existingBytes(): Long =
        if (partFile.exists()) partFile.length() else 0L

    override fun publish(finalName: String): String {
        val safeName = File(finalName).name.ifBlank { "received_${file.fileId}" }
        if (!partFile.exists()) throw IOException("missing received data")

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishViaMediaStore(safeName)
        } else {
            publishToPublicDownloads(safeName)
        }
    }

    override fun discard() {
        if (partFile.exists()) partFile.delete()
    }

    // ------------------------------------------------------------- Android 10+

    private fun publishViaMediaStore(safeName: String): String {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
            throw IOException("MediaStore publish requires Android 10+")
        }
        val resolver = context.contentResolver
        val name = uniqueName(existingMediaStoreNames(resolver), safeName)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, file.mime)
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER
            )
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val item = resolver.insert(collection, values)
            ?: throw IOException("cannot create a download entry")
        try {
            resolver.openOutputStream(item)?.use { out ->
                partFile.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IOException("cannot open download stream")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(item, values, null, null)
        } catch (e: Exception) {
            resolver.delete(item, null, null)
            throw e
        }
        partFile.delete()
        return "$FOLDER_DISPLAY/$name"
    }

    private fun existingMediaStoreNames(resolver: android.content.ContentResolver): Set<String> {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return emptySet()
        val names = mutableSetOf<String>()
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads.DISPLAY_NAME),
            "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
            arrayOf("%/$FOLDER/%"),
            null
        )?.use { cursor ->
            val idx = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                cursor.getString(idx)?.let { names.add(it) }
            }
        }
        return names
    }

    // ------------------------------------------------------------- Android 8-9

    private fun publishToPublicDownloads(safeName: String): String {
        val canWritePublic = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED

        val baseDir = if (canWritePublic) {
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                FOLDER
            )
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER)
        }
        if (!baseDir.exists() && !baseDir.mkdirs()) {
            throw IOException("cannot create ${baseDir.name}")
        }
        val name = uniqueName(
            baseDir.listFiles()?.map { it.name }?.toSet() ?: emptySet(),
            safeName
        )
        val target = File(baseDir, name)
        // Same filesystem in practice; fall back to copy when rename fails.
        if (!partFile.renameTo(target)) {
            partFile.inputStream().use { input ->
                target.outputStream().use { out -> input.copyTo(out) }
            }
            partFile.delete()
        }
        return target.absolutePath
    }

    companion object {
        const val FOLDER = "SwipeDrop"
        const val FOLDER_DISPLAY = "Download/SwipeDrop"

        fun incomingDir(context: Context): File {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "incoming")
            if (!dir.exists() && !dir.mkdirs()) {
                Log.w("SwipeDrop_IO", "cannot create incoming dir ${dir.absolutePath}")
                // Writes into it will fail loudly later with a real reason.
            }
            return dir
        }

        private fun sanitize(fileId: String): String =
            fileId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64)
    }
}

/**
 * Returns [name], or "base (1).ext", "base (2).ext"… until it is free.
 * Pure function — unit tested. The final uniqueness check happens at
 * creation time (rename/insert); a lost race produces a unique-name retry
 * upstream rather than a silent overwrite.
 */
fun uniqueName(existing: Collection<String>, name: String): String {
    if (name !in existing) return name
    val dot = name.lastIndexOf('.')
    val hasExt = dot > 0
    val base = if (hasExt) name.substring(0, dot) else name
    val ext = if (hasExt) name.substring(dot) else ""
    var i = 1
    while (i < 10_000) {
        val candidate = "$base ($i)$ext"
        if (candidate !in existing) return candidate
        i++
    }
    return "$base (${System.currentTimeMillis()})$ext"
}
