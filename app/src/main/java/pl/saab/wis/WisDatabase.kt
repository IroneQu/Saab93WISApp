package pl.saab.wis

import android.database.sqlite.SQLiteDatabase
import java.io.Closeable
import java.io.File
import java.util.Locale

class WisDatabase private constructor(
    private val db: SQLiteDatabase,
    private val hasNodeTitlePl: Boolean,
    private val hasSeTitlePl: Boolean,
    private val hasSeCrumbPl: Boolean
) : Closeable {

    companion object {
        private val TOKEN_REGEX = Regex("[\\p{L}\\p{N}]+")

        fun open(file: File): WisDatabase {
            val sqlDb = SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            sqlDb.rawQuery("PRAGMA cache_size = -16384", null).close()
            sqlDb.rawQuery("PRAGMA temp_store = MEMORY", null).close()
            val hasNodeTitlePl = hasColumn(sqlDb, "nodes", "title_pl")
            val hasSeTitlePl = hasColumn(sqlDb, "search_entries", "title_pl")
            val hasSeCrumbPl = hasColumn(sqlDb, "search_entries", "crumb_pl")
            return WisDatabase(sqlDb, hasNodeTitlePl, hasSeTitlePl, hasSeCrumbPl)
        }

        private fun hasColumn(db: SQLiteDatabase, table: String, column: String): Boolean {
            return try {
                db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    var found = false
                    while (c.moveToNext()) {
                        if (nameIdx >= 0 && c.getString(nameIdx).equals(column, ignoreCase = true)) {
                            found = true
                            break
                        }
                    }
                    found
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    fun getYears(): List<String> {
        val out = mutableListOf<String>()
        db.rawQuery("SELECT year FROM years ORDER BY year", null).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    fun getChildren(year: String, parentId: Long): List<TreeNode> {
        val titlePlExpr = if (hasNodeTitlePl) "COALESCE(title_pl, '')" else "''"
        val out = mutableListOf<TreeNode>()
        db.rawQuery(
            """
            SELECT id, parent_id, kind, code, title, $titlePlExpr, doc_file, doc_count
            FROM nodes
            WHERE year = ? AND parent_id = ?
            ORDER BY sort_order, id
            """.trimIndent(),
            arrayOf(year, parentId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    TreeNode(
                        id = c.getLong(0),
                        parentId = c.getLong(1),
                        kind = c.getString(2),
                        code = if (c.isNull(3)) null else c.getString(3),
                        title = TextSanitizer.fixMojibake(c.getString(4) ?: ""),
                        titlePl = TextSanitizer.fixMojibake(c.getString(5) ?: ""),
                        docFile = if (c.isNull(6)) null else c.getString(6),
                        docCount = c.getInt(7)
                    )
                )
            }
        }
        return out
    }

    fun getDocTitles(year: String, docFile: String): Pair<String, String>? {
        val clean = docFile.substringBefore("#").lowercase(Locale.ROOT)
        val titlePlExpr = if (hasSeTitlePl) "COALESCE(NULLIF(MAX(title_pl), ''), '')" else "''"

        val byYear = db.rawQuery(
            """
            SELECT MIN(title), $titlePlExpr
            FROM search_entries
            WHERE year = ? AND doc_file = ?
            GROUP BY doc_file
            LIMIT 1
            """.trimIndent(),
            arrayOf(year, clean)
        ).use { c ->
            if (c.moveToFirst()) {
                TextSanitizer.fixMojibake(c.getString(0) ?: "") to
                    TextSanitizer.fixMojibake(c.getString(1) ?: "")
            } else {
                null
            }
        }
        if (byYear != null) return byYear

        return db.rawQuery(
            """
            SELECT MIN(title), $titlePlExpr
            FROM search_entries
            WHERE doc_file = ?
            GROUP BY doc_file
            LIMIT 1
            """.trimIndent(),
            arrayOf(clean)
        ).use { c ->
            if (c.moveToFirst()) {
                TextSanitizer.fixMojibake(c.getString(0) ?: "") to
                    TextSanitizer.fixMojibake(c.getString(1) ?: "")
            } else {
                null
            }
        }
    }

    fun getAncestorChain(year: String, catCode: String): List<Long>? {
        val targetId = db.rawQuery(
            """
            SELECT id FROM nodes
            WHERE year = ? AND code = ?
            ORDER BY CASE WHEN kind = 'group' THEN 0 ELSE 1 END, id
            LIMIT 1
            """.trimIndent(),
            arrayOf(year, catCode)
        ).use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        } ?: return null

        val chain = mutableListOf<Long>()
        val visited = mutableSetOf<Long>()
        var cur = targetId
        while (cur != 0L && visited.add(cur) && chain.size < 12) {
            chain.add(cur)
            cur = db.rawQuery(
                "SELECT parent_id FROM nodes WHERE id = ?",
                arrayOf(cur.toString())
            ).use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
        }
        return chain.reversed()
    }

    fun search(
        year: String,
        rawQuery: String,
        includeFullText: Boolean,
        limit: Int = 150
    ): List<SearchHit> {
        val rawTokens = TOKEN_REGEX.findAll(rawQuery)
            .map { it.value.lowercase(Locale.ROOT) }
            .distinct()
            .toList()
        if (rawTokens.isEmpty()) return emptyList()
        val tokens = rawTokens.filter { it.length >= 2 }.ifEmpty { rawTokens }

        val titlePlSelect = if (hasSeTitlePl) "COALESCE(NULLIF(MAX(title_pl), ''), '')" else "''"
        val crumbPlSelect = if (hasSeCrumbPl) "COALESCE(NULLIF(MAX(crumb_pl), ''), '')" else "''"
        val ftsTitlePlSelect = if (hasSeTitlePl) "COALESCE(NULLIF(MAX(se.title_pl), ''), '')" else "''"
        val ftsCrumbPlSelect = if (hasSeCrumbPl) "COALESCE(NULLIF(MAX(se.crumb_pl), ''), '')" else "''"

        val merged = LinkedHashMap<String, SearchHit>()

        val whereParts = StringBuilder("year = ?")
        val args = mutableListOf(year)
        for (tok in tokens) {
            val pat = "%$tok%"
            val folded = TextSanitizer.foldPolish(tok)
            whereParts.append(" AND (LOWER(title) LIKE ?")
            args.add(pat)
            if (hasSeTitlePl) {
                whereParts.append(" OR LOWER(title_pl) LIKE ?")
                args.add(pat)
            }
            whereParts.append(" OR LOWER(crumb) LIKE ?")
            args.add(pat)
            if (hasSeCrumbPl) {
                whereParts.append(" OR LOWER(crumb_pl) LIKE ?")
                args.add(pat)
            }
            whereParts.append(" OR LOWER(meta) LIKE ?")
            args.add(pat)
            if (folded != tok) {
                whereParts.append(" OR LOWER(meta) LIKE ?")
                args.add("%$folded%")
            }
            whereParts.append(")")
        }

        val firstPat = "%${tokens[0]}%"
        val orderCond = if (hasSeTitlePl) {
            args.add(firstPat)
            args.add(firstPat)
            "(LOWER(title) LIKE ? OR LOWER(title_pl) LIKE ?)"
        } else {
            args.add(firstPat)
            "LOWER(title) LIKE ?"
        }
        args.add(limit.toString())

        db.rawQuery(
            """
            SELECT doc_file, MIN(title), MIN(crumb), $titlePlSelect, $crumbPlSelect
            FROM search_entries
            WHERE $whereParts
            GROUP BY doc_file
            ORDER BY MIN(CASE WHEN $orderCond THEN 0 ELSE 1 END), MIN(title)
            LIMIT ?
            """.trimIndent(),
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                val df = c.getString(0)
                merged[df] = SearchHit(
                    docFile = df,
                    title = TextSanitizer.fixMojibake(c.getString(1) ?: ""),
                    crumb = TextSanitizer.fixMojibake(c.getString(2) ?: ""),
                    titlePl = TextSanitizer.fixMojibake(c.getString(3) ?: ""),
                    crumbPl = TextSanitizer.fixMojibake(c.getString(4) ?: "")
                )
            }
        }

        val ftsTokens = tokens.filter { it.length >= 2 }
        if (includeFullText && ftsTokens.isNotEmpty() && merged.size < limit) {
            val matchQuery = ftsTokens.joinToString(" ") { "$it*" }
            val remaining = limit - merged.size
            try {
                db.rawQuery(
                    """
                    SELECT se.doc_file, MIN(se.title), MIN(se.crumb), $ftsTitlePlSelect, $ftsCrumbPlSelect
                    FROM docs_fts f
                    JOIN search_entries se ON se.doc_file = f.doc_file
                    WHERE se.year = ? AND docs_fts MATCH ?
                    GROUP BY se.doc_file
                    LIMIT ?
                    """.trimIndent(),
                    arrayOf(year, matchQuery, (remaining + merged.size).toString())
                ).use { c ->
                    while (c.moveToNext() && merged.size < limit) {
                        val df = c.getString(0)
                        if (!merged.containsKey(df)) {
                            merged[df] = SearchHit(
                                docFile = df,
                                title = TextSanitizer.fixMojibake(c.getString(1) ?: ""),
                                crumb = TextSanitizer.fixMojibake(c.getString(2) ?: ""),
                                titlePl = TextSanitizer.fixMojibake(c.getString(3) ?: ""),
                                crumbPl = TextSanitizer.fixMojibake(c.getString(4) ?: "")
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                // Pomijamy nietypowe zapytania FTS4 bez wywalania aplikacji
            }
        }

        return merged.values.toList()
    }

    override fun close() {
        db.close()
    }
}