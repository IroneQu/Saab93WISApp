package pl.saab.wis

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipFile

class WisStorage(private val context: Context) {

    companion object {
        private const val COPY_BUFFER_BYTES = 256 * 1024
        private const val PROGRESS_STEP_BYTES = 1024 * 1024L
        private const val SAFETY_MARGIN_BYTES = 64L * 1024 * 1024
    }

    @Volatile
    var activeProfile: SaabProfile = SaabProfile.S93NG
        private set

    @Volatile
    var database: WisDatabase? = null
        private set

    @Volatile
    var zipFile: ZipFile? = null
        private set

    @Volatile
    var ftDatabase: FaultTraceDatabase? = null
        private set

    private fun fileFor(profile: SaabProfile, slot: WisFileSlot): File =
        File(context.filesDir, profile.fileName(slot))

    @Synchronized
    fun migrateLegacyAndCleanup() {
        val dir = context.filesDir
        dir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".tmp") || f.name.endsWith(".bak")) {
                f.delete()
            }
        }
        val legacyPairs = listOf(
            "wis.db" to SaabProfile.S93NG.dbName,
            "wis_assets.zip" to SaabProfile.S93NG.zipName,
            "wis_ft.db" to SaabProfile.S93NG.ftDbName
        )
        for ((oldName, newName) in legacyPairs) {
            val oldFile = File(dir, oldName)
            val newFile = File(dir, newName)
            if (oldFile.exists() && !newFile.exists()) {
                oldFile.renameTo(newFile)
            }
        }
    }

    fun getStatus(profile: SaabProfile = activeProfile): SetupStatus {
        val db = fileFor(profile, WisFileSlot.DB)
        val zip = fileFor(profile, WisFileSlot.ZIP)
        val ft = fileFor(profile, WisFileSlot.FT_DB)
        return SetupStatus(
            hasDb = db.exists() && db.length() > 1024,
            hasZip = zip.exists() && zip.length() > 1024,
            hasFtDb = ft.exists() && ft.length() > 1024,
            dbSizeMb = if (db.exists()) db.length() / (1024 * 1024) else 0,
            zipSizeMb = if (zip.exists()) zip.length() / (1024 * 1024) else 0,
            ftDbSizeMb = if (ft.exists()) ft.length() / (1024 * 1024) else 0
        )
    }

    fun getAllStatuses(): Map<SaabProfile, SetupStatus> =
        SaabProfile.entries.associateWith { getStatus(it) }

    @Synchronized
    fun switchProfile(profile: SaabProfile): Boolean {
        if (activeProfile != profile) {
            closeAll()
            activeProfile = profile
        }
        return openAllIfAvailable()
    }

    @Synchronized
    fun deleteProfileFiles(profile: SaabProfile) {
        if (activeProfile == profile) closeAll()
        WisFileSlot.entries.forEach { slot ->
            val f = fileFor(profile, slot)
            if (f.exists()) f.delete()
        }
    }

    @Synchronized
    fun openAllIfAvailable(): Boolean {
        val profile = activeProfile
        val st = getStatus(profile)
        if (st.hasFtDb && ftDatabase == null) {
            try {
                ftDatabase = FaultTraceDatabase.open(fileFor(profile, WisFileSlot.FT_DB))
            } catch (_: Exception) {
                try { ftDatabase?.close() } catch (_: Exception) {}
                ftDatabase = null
            }
        }
        if (!st.isReady) return false
        return try {
            if (database == null) {
                database = WisDatabase.open(fileFor(profile, WisFileSlot.DB))
            }
            if (zipFile == null) {
                zipFile = ZipFile(fileFor(profile, WisFileSlot.ZIP))
            }
            true
        } catch (_: Exception) {
            closeMain()
            false
        }
    }

    @Synchronized
    private fun closeMain() {
        try { database?.close() } catch (_: Exception) {}
        database = null
        try { zipFile?.close() } catch (_: Exception) {}
        zipFile = null
    }

    @Synchronized
    fun closeAll() {
        closeMain()
        try { ftDatabase?.close() } catch (_: Exception) {}
        ftDatabase = null
    }

    @Synchronized
    private fun closeSingle(profile: SaabProfile, slot: WisFileSlot) {
        if (activeProfile != profile) return
        when (slot) {
            WisFileSlot.DB -> {
                try { database?.close() } catch (_: Exception) {}
                database = null
            }
            WisFileSlot.ZIP -> {
                try { zipFile?.close() } catch (_: Exception) {}
                zipFile = null
            }
            WisFileSlot.FT_DB -> {
                try { ftDatabase?.close() } catch (_: Exception) {}
                ftDatabase = null
            }
        }
    }

    fun queryDisplayName(uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    private fun queryContentLength(uri: Uri): Long = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L } ?: -1L
    } catch (_: Exception) {
        -1L
    }

    fun copyAndValidate(
        uri: Uri,
        profile: SaabProfile,
        slot: WisFileSlot,
        onProgress: (copied: Long, total: Long) -> Unit
    ) {
        val targetName = profile.fileName(slot)
        val total = queryContentLength(uri)
        if (total > 0) {
            val needed = total + SAFETY_MARGIN_BYTES
            val free = context.filesDir.usableSpace
            if (free < needed) {
                throw IllegalStateException(
                    "Za mało miejsca w pamięci telefonu (wolne: ${free / (1024 * 1024)} MB, potrzeba: ${needed / (1024 * 1024)} MB)."
                )
            }
        }

        val tmp = File(context.filesDir, "$targetName.tmp")
        if (tmp.exists()) tmp.delete()

        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Nie udało się otworzyć wybranego pliku.")

        var copied = 0L
        var lastReported = 0L
        try {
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
                    dst.fd.sync()
                }
            }
            if (copied == 0L) {
                throw IllegalArgumentException("Wybrany plik ($targetName) jest pusty.")
            }
            onProgress(copied, if (total > 0) total else copied)

            when (slot) {
                WisFileSlot.DB -> validateDb(tmp, targetName)
                WisFileSlot.ZIP -> validateZip(tmp, targetName)
                WisFileSlot.FT_DB -> validateFtDb(tmp, targetName)
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }

        val target = fileFor(profile, slot)
        val bak = File(context.filesDir, "$targetName.bak")
        synchronized(this) {
            closeSingle(profile, slot)
            if (bak.exists()) bak.delete()
            val hadExisting = target.exists()
            if (hadExisting && !target.renameTo(bak)) {
                throw IllegalStateException("Nie udało się przygotować podmiany pliku $targetName.")
            }
            val replaced = if (tmp.renameTo(target)) {
                true
            } else {
                try {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                    true
                } catch (_: Exception) {
                    if (target.exists()) target.delete()
                    false
                }
            }
            if (!replaced) {
                if (hadExisting && bak.exists()) bak.renameTo(target)
                tmp.delete()
                throw IllegalStateException("Nie udało się zapisać pliku $targetName (przywrócono poprzednią wersję).")
            }
            if (bak.exists()) bak.delete()
            if (activeProfile == profile) {
                openAllIfAvailable()
            }
        }
    }

    private fun validateDb(file: File, label: String) {
        val testDb = try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
        } catch (_: Exception) {
            throw IllegalArgumentException("To nie jest poprawny plik bazy SQLite ($label).")
        }
        testDb.use { db ->
            val count = try {
                db.rawQuery("SELECT COUNT(*) FROM years", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
            } catch (_: Exception) {
                throw IllegalArgumentException("Plik $label nie zawiera tabeli 'years' z pakietu WIS.")
            }
            if (count <= 0) {
                throw IllegalArgumentException("Baza $label jest pusta.")
            }
        }
    }

    private fun validateFtDb(file: File, label: String) {
        val testDb = try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
        } catch (_: Exception) {
            throw IllegalArgumentException("To nie jest poprawny plik bazy SQLite ($label).")
        }
        testDb.use { db ->
            val count = try {
                db.rawQuery("SELECT COUNT(*) FROM entries", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
            } catch (_: Exception) {
                throw IllegalArgumentException("Plik $label nie zawiera tabeli 'entries' z pakietu FaultTrace.")
            }
            if (count <= 0) {
                throw IllegalArgumentException("Baza $label jest pusta.")
            }
        }
    }

    private fun validateZip(file: File, label: String) {
        val z = try {
            ZipFile(file)
        } catch (_: Exception) {
            throw IllegalArgumentException("To nie jest poprawne archiwum ZIP ($label).")
        }
        z.use { zip ->
            val entries = zip.entries()
            var hasDocs = false
            while (entries.hasMoreElements()) {
                if (entries.nextElement().name.lowercase(Locale.ROOT).startsWith("docs/")) {
                    hasDocs = true
                    break
                }
            }
            if (!hasDocs) {
                throw IllegalArgumentException("Archiwum $label nie zawiera folderu docs/ z procedurami.")
            }
        }
    }
}