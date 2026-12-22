package pl.saab.wis

import android.database.sqlite.SQLiteDatabase
import java.io.Closeable
import java.io.File
import java.util.Locale

class FaultTraceDatabase private constructor(private val db: SQLiteDatabase) : Closeable {

    companion object {
        fun open(file: File): FaultTraceDatabase {
            val sqlDb = SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            sqlDb.rawQuery("PRAGMA cache_size = -16384", null).close()
            sqlDb.rawQuery("PRAGMA temp_store = MEMORY", null).close()
            return FaultTraceDatabase(sqlDb)
        }
    }

    fun getEcmGroups(year: Int?): List<FtEcmGroup> {
        val sql = if (year != null) {
            """
            SELECT ecm_name, COUNT(*)
            FROM dtc_index
            WHERE model_year = ?
            GROUP BY ecm_name
            ORDER BY UPPER(ecm_name), ecm_name
            """.trimIndent()
        } else {
            """
            SELECT ecm_name, COUNT(*)
            FROM dtc_index
            GROUP BY ecm_name
            ORDER BY UPPER(ecm_name), ecm_name
            """.trimIndent()
        }
        val args = if (year != null) arrayOf(year.toString()) else emptyArray()
        val out = mutableListOf<FtEcmGroup>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val name = (c.getString(0) ?: "").trim()
                if (name.isNotEmpty()) {
                    out.add(FtEcmGroup(ecmName = name, count = c.getInt(1)))
                }
            }
        }
        return out
    }

    fun getDtcByEcm(year: Int?, ecmName: String, lang: String): List<FtDtcHit> {
        val sympExpr = if (lang == "pl") {
            "COALESCE(NULLIF(sympdesc_pl, ''), sympdesc_en, '')"
        } else {
            "COALESCE(sympdesc_en, '')"
        }
        val where = if (year != null) "ecm_name = ? AND model_year = ?" else "ecm_name = ?"
        val args = if (year != null) arrayOf(ecmName, year.toString()) else arrayOf(ecmName)
        val out = mutableListOf<FtDtcHit>()
        db.rawQuery(
            """
            SELECT model_year, ecm_name, dtc_raw, $sympExpr, step_zip, entry_id, resolve_status
            FROM dtc_index
            WHERE $where
            ORDER BY dtc_norm, dtc_raw, model_year
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    FtDtcHit(
                        modelYear = c.getInt(0),
                        ecmName = c.getString(1) ?: "",
                        dtcRaw = TextSanitizer.fixMojibake(c.getString(2) ?: ""),
                        symptom = TextSanitizer.fixMojibake(c.getString(3) ?: ""),
                        stepZip = c.getString(4) ?: "",
                        entryId = c.getString(5) ?: "",
                        resolveStatus = c.getString(6) ?: "missing"
                    )
                )
            }
        }
        return out
    }

    fun searchDtc(
        year: Int?,
        rawQuery: String,
        lang: String,
        limit: Int = 100
    ): List<FtDtcHit> {
        val q = rawQuery.trim().uppercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        val qPlLower = rawQuery.trim().lowercase(Locale.forLanguageTag("pl-PL"))
        val compact = q.replace("\\s+".toRegex(), "")
        val sympExpr = if (lang == "pl") {
            "COALESCE(NULLIF(sympdesc_pl, ''), sympdesc_en, '')"
        } else {
            "COALESCE(sympdesc_en, '')"
        }

        val where = StringBuilder(
            "(dtc_norm LIKE ? OR dtc_base LIKE ? OR UPPER(ecm_name) LIKE ? OR UPPER($sympExpr) LIKE ? OR $sympExpr LIKE ?)"
        )
        val args = mutableListOf("%$compact%", "%$compact%", "%$q%", "%$q%", "%$qPlLower%")
        if (year != null) {
            where.append(" AND model_year = ?")
            args.add(year.toString())
        }
        args.add(limit.toString())

        val out = mutableListOf<FtDtcHit>()
        db.rawQuery(
            """
            SELECT model_year, ecm_name, dtc_raw, $sympExpr, step_zip, entry_id, resolve_status
            FROM dtc_index
            WHERE $where
            ORDER BY CASE WHEN dtc_norm = ? THEN 0 WHEN dtc_base = ? THEN 1 ELSE 2 END, model_year, ecm_name, dtc_raw
            LIMIT ?
            """.trimIndent(),
            (args.dropLast(1) + listOf(compact, compact, args.last())).toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    FtDtcHit(
                        modelYear = c.getInt(0),
                        ecmName = c.getString(1) ?: "",
                        dtcRaw = TextSanitizer.fixMojibake(c.getString(2) ?: ""),
                        symptom = TextSanitizer.fixMojibake(c.getString(3) ?: ""),
                        stepZip = c.getString(4) ?: "",
                        entryId = c.getString(5) ?: "",
                        resolveStatus = c.getString(6) ?: "missing"
                    )
                )
            }
        }
        return out
    }

    fun getEntryTarget(entryId: String): Pair<String, String>? {
        return db.rawQuery(
            "SELECT resolved_step, resolved_node FROM entries WHERE entry_id = ? AND resolve_status = 'ok' LIMIT 1",
            arrayOf(entryId)
        ).use { c ->
            if (c.moveToFirst()) c.getString(0) to c.getString(1) else null
        }
    }

    fun getNode(stepZip: String, nodeId: String, lang: String): FtNodeDetail? {
        val titleExpr = if (lang == "pl") "COALESCE(NULLIF(title_pl, ''), title_en, '')" else "COALESCE(title_en, '')"
        val bodyExpr = if (lang == "pl") "COALESCE(NULLIF(body_pl, ''), body_en, '')" else "COALESCE(body_en, '')"
        val qExpr = if (lang == "pl") "COALESCE(NULLIF(question_pl, ''), question_en, '')" else "COALESCE(question_en, '')"

        val nodeTuple = db.rawQuery(
            """
            SELECT $titleExpr, $bodyExpr, COALESCE(body_html, ''), $qExpr
            FROM nodes
            WHERE step_zip = ? AND node_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(stepZip, nodeId)
        ).use { c ->
            if (c.moveToFirst()) {
                arrayOf(
                    TextSanitizer.fixMojibake(c.getString(0) ?: ""),
                    TextSanitizer.fixMojibake(c.getString(1) ?: ""),
                    TextSanitizer.fixMojibake(c.getString(2) ?: ""),
                    TextSanitizer.fixMojibake(c.getString(3) ?: "")
                )
            } else {
                null
            }
        } ?: return null

        val labelExpr = if (lang == "pl") "COALESCE(NULLIF(label_pl, ''), label_en, '')" else "COALESCE(label_en, '')"
        val nextFallback = if (lang == "pl") "Dalej" else "Next"
        val edges = mutableListOf<FtEdge>()
        db.rawQuery(
            """
            SELECT $labelExpr, cmd, to_step, to_node, resolve_status
            FROM edges
            WHERE from_step = ? AND from_node = ?
            ORDER BY sort_order
            """.trimIndent(),
            arrayOf(stepZip, nodeId)
        ).use { c ->
            while (c.moveToNext()) {
                val rawLbl = TextSanitizer.fixMojibake(c.getString(0) ?: "").trim()
                val status = c.getString(4) ?: "missing"
                edges.add(
                    FtEdge(
                        label = rawLbl.ifEmpty { if (status == "terminal") "OK" else nextFallback },
                        cmd = c.getString(1) ?: "",
                        toStep = c.getString(2) ?: "",
                        toNode = c.getString(3) ?: "",
                        resolveStatus = status
                    )
                )
            }
        }

        val assets = mutableListOf<String>()
        db.rawQuery(
            """
            SELECT asset_key
            FROM node_assets
            WHERE step_zip = ? AND node_id = ?
            """.trimIndent(),
            arrayOf(stepZip, nodeId)
        ).use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0) ?: continue
                if (key.isNotBlank() && key !in assets) assets.add(key)
            }
        }

        return FtNodeDetail(
            stepZip = stepZip,
            nodeId = nodeId,
            title = nodeTuple[0],
            bodyText = nodeTuple[1],
            bodyHtml = nodeTuple[2],
            question = nodeTuple[3],
            edges = edges,
            assets = assets
        )
    }

    fun getAsset(assetKey: String): Pair<String, ByteArray>? {
        val clean = assetKey.trimStart('/').lowercase(Locale.ROOT)
        return db.rawQuery(
            "SELECT mime, data FROM assets WHERE asset_key = ? LIMIT 1",
            arrayOf(clean)
        ).use { c ->
            if (c.moveToFirst()) c.getString(0) to c.getBlob(1) else null
        }
    }

    fun getCompDoc(compId: String): String? {
        return db.rawQuery(
            "SELECT docid FROM comp_refs WHERE compid = ? LIMIT 1",
            arrayOf(compId)
        ).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    override fun close() {
        db.close()
    }
}