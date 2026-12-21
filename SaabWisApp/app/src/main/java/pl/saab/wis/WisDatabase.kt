package pl.saab.wis

import android.database.sqlite.SQLiteDatabase
import java.io.Closeable
import java.io.File
import java.util.Locale

class WisDatabase private constructor(private val db: SQLiteDatabase) : Closeable {

    companion object {
        private val TOKEN_REGEX = Regex("[\\p{L}\\p{N}]+")

        fun open(file: File): WisDatabase {
            val sqlDb = SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            return WisDatabase(sqlDb)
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
        val out = mutableListOf<TreeNode>()
        db.rawQuery(
            """
            SELECT id, parent_id, kind, code, title, doc_file, doc_count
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
                        title = c.getString(4),
                        docFile = if (c.isNull(5)) null else c.getString(5),
                        docCount = c.getInt(6)
                    )
                )
            }
        }
        return out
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

        val merged = LinkedHashMap<String, SearchHit>()

        // 1. Szybkie wyszukiwanie w tytułach, ścieżkach, kodach DTC i <sisub>
        val whereParts = StringBuilder("year = ?")
        val args = mutableListOf(year)
        for (tok in tokens) {
            val pat = "%$tok%"
            whereParts.append(" AND (LOWER(title) LIKE ? OR LOWER(crumb) LIKE ? OR LOWER(meta) LIKE ?)")
            args.add(pat)
            args.add(pat)
            args.add(pat)
        }
        args.add("%${tokens[0]}%")
        args.add(limit.toString())

        db.rawQuery(
            """
            SELECT doc_file, MIN(title), MIN(crumb)
            FROM search_entries
            WHERE $whereParts
            GROUP BY doc_file
            ORDER BY MIN(CASE WHEN LOWER(title) LIKE ? THEN 0 ELSE 1 END), MIN(title)
            LIMIT ?
            """.trimIndent(),
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                val df = c.getString(0)
                merged[df] = SearchHit(df, c.getString(1), c.getString(2))
            }
        }

        // 2. Pełny tekst procedur HTML przez FTS4
        val ftsTokens = tokens.filter { it.length >= 2 }
        if (includeFullText && ftsTokens.isNotEmpty() && merged.size < limit) {
            val matchQuery = ftsTokens.joinToString(" ") { "$it*" }
            val remaining = limit - merged.size
            try {
                db.rawQuery(
                    """
                    SELECT se.doc_file, MIN(se.title), MIN(se.crumb)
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
                            merged[df] = SearchHit(df, c.getString(1), c.getString(2))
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