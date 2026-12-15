package io.github.astronyd.astroanime.database

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import io.github.astronyd.astroanime.core.AstroBackupPayload
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Shared SAF and fallback local-storage file helpers for Android JSON backup/restore.
 */
object AstroBackupFiles {
    fun writeBackupUri(context: Context, uri: Uri, json: String) {
        val resolver = context.contentResolver
        val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: resolver.openOutputStream(uri)
            ?: error("Could not open selected destination for writing")
        out.use { stream ->
            stream.write(json.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
    }

    fun readStreamBounded(context: Context, uri: Uri): String {
        val stream = context.contentResolver.openInputStream(uri)
            ?: error("Could not open selected backup file")
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        stream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > AstroBackupPayload.MAX_BACKUP_BYTES) {
                    throw IllegalArgumentException("Backup file exceeds 10 MiB safety limit")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun writeFallbackBackup(
        context: Context,
        json: String,
        baseName: String = "astroanime-backup",
    ): String {
        val stampedName = "$baseName-${System.currentTimeMillis() / 1000L}.json"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, stampedName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOWNLOADS}/astroAnime",
                    )
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    writeBackupUri(context, uri, json)
                    return "Download/astroAnime/$stampedName"
                }
            }
        }
        val dir = context.getExternalFilesDir("backups") ?: File(context.filesDir, "backups")
        dir.mkdirs()
        val file = File(dir, stampedName)
        file.writeText(json, Charsets.UTF_8)
        return file.absolutePath
    }

    fun readLatestAppBackup(context: Context): Pair<String, String>? {
        val dir = context.getExternalFilesDir("backups") ?: File(context.filesDir, "backups")
        val latest = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.maxByOrNull { it.lastModified() }
            ?: return null
        if (latest.length() > AstroBackupPayload.MAX_BACKUP_BYTES.toLong()) {
            throw IllegalArgumentException("Backup file exceeds 10 MiB safety limit")
        }
        return latest.name to latest.readText(Charsets.UTF_8)
    }
}
