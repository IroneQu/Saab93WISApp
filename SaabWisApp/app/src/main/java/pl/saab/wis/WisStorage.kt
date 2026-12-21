package pl.saab.wis

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

class WisStorage(private val context: Context) {

    companion object {
        const val DB_NAME = "wis.db"
        const val ZIP_NAME = "wis_assets.zip"
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_STEP_BYTES = 512 * 1024L
    }

    @Volatile
    var database: WisDatabase? = null
        private set

    @Volatile
    var zipFile: ZipFile? = null
        private set

    private fun dbFile(): File = File(context.filesDir, DB_NAME)
    private fun zipAssetFile(): File = File(context.filesDir, ZIP_NAME)

    fun getStatus(): SetupStatus {
        val db = dbFile()
        val zip = zipAssetFile()
        return SetupStatus(
            hasDb = db.exists() && db.length() > 1024,
            hasZip = zip.exists() && zip.length() > 1024,
            dbSizeMb = if (db.exists()) db.length() / (1024 * 1024) else 0,
            zipSizeMb = if (zip.exists()) zip.length() / (1024 * 1024) else 0
        )
    }

    @Synchronized
    fun openAllIfAvailable(): Boolean {
        val st = getStatus()
        if (!st.isReady) return false
        return try {
            if (database == null) {
                database = WisDatabase.open(dbFile())
            }
            if (zipFile == null) {
                zipFile = ZipFile(zipAssetFile())
            }
            true
        } catch (_: Exception) {
            closeAll()
            false
        }
    }

    @Synchronized
    fun closeAll() {
        try { database?.close() } catch (_: Exception) {}
        database = null
        try { zipFile?.close() } catch (_: Exception) {}
        zipFile = null
    }

    @Synchronized
    private fun closeSingle(targetName: String) {
        if (targetName == DB_NAME) {
            try { database?.close() } catch (_: Exception) {}
            database = null
        } else if (targetName == ZIP_NAME) {
            try { zipFile?.close() } catch (_: Exception) {}
            zipFile = null
        }
    }

    private fun queryContentLength(uri: Uri): Long {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
                } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    fun copyAndValidate(
        uri: Uri,
        targetName: String,
        onProgress: (copied: Long, total: Long) -> Unit
    ) {
        require(targetName == DB_NAME || targetName == ZIP_NAME)
        val total = queryContentLength(uri)
        val tmp = File(context.filesDir, "$targetName.tmp")
        if (tmp.exists()) tmp.delete()

        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Nie udało się otworzyć wybranego pliku.")

        var copied = 0L
        var lastReported = 0L
        input.use { src ->
            FileOutputStream(tmp).use { dst ->
                val buf = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val read = src.read(buf)
                    if (read <= 0) break
                    dst.write(buf, 0, read)
                    copied += read
                    if (copied - lastReported >= PROGRESS_STEP_BYTES) {
                        lastReported = copied
                        onProgress(copied, total)
                    }
                }
                dst.flush()
            }
        }
        onProgress(copied, if (total > 0) total else copied)

        try {
            if (targetName == DB_NAME) validateDb(tmp) else validateZip(tmp)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }

        val target = File(context.filesDir, targetName)
        closeSingle(targetName)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        openAllIfAvailable()
    }

    private fun validateDb(file: File) {
        val testDb = try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
        } catch (_: Exception) {
            throw IllegalArgumentException("To nie jest poprawny plik bazy SQLite (wis.db).")
        }
        testDb.use { db ->
            val count = try {
                db.rawQuery("SELECT COUNT(*) FROM years", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
            } catch (_: Exception) {
                throw IllegalArgumentException("Plik nie zawiera tabeli 'years' z pakietu WIS.")
            }
            if (count <= 0) {
                throw IllegalArgumentException("Baza wis.db jest pusta.")
            }
        }
    }

    private fun validateZip(file: File) {
        val z = try {
            ZipFile(file)
        } catch (_: Exception) {
            throw IllegalArgumentException("To nie jest poprawne archiwum ZIP (wis_assets.zip).")
        }
        z.use { zip ->
            val entries = zip.entries()
            var hasDocs = false
            while (entries.hasMoreElements()) {
                if (entries.nextElement().name.startsWith("docs/")) {
                    hasDocs = true
                    break
                }
            }
            if (!hasDocs) {
                throw IllegalArgumentException("Archiwum nie zawiera folderu docs/ z procedurami.")
            }
        }
    }
}