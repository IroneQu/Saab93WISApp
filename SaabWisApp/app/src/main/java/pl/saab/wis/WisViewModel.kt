package pl.saab.wis

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.zip.ZipFile

class WisViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val PREFS_NAME = "saab_wis_prefs"
        private const val KEY_YEAR = "selected_year"
        private const val KEY_BOOKMARKS = "bookmarks"
        const val ASSET_HOST_PREFIX = "https://appassets.androidplatform.net/wis/docs/"
    }

    private val storage = WisStorage(application)
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var searchJob: Job? = null
    private var loadSeq = 0

    var ui by mutableStateOf(WisUiState())
        private set

    init {
        val savedBookmarks = loadBookmarks()
        ui = ui.copy(bookmarks = savedBookmarks)
        refreshDataState()
    }

    fun zipFile(): ZipFile? = storage.zipFile

    private fun refreshDataState() {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val st = storage.getStatus()
                val ready = if (st.isReady) storage.openAllIfAvailable() else false
                val db = if (ready) storage.database else null
                val years = db?.getYears().orEmpty()
                val savedYear = prefs.getString(KEY_YEAR, null)
                val activeYear = when {
                    savedYear != null && savedYear in years -> savedYear
                    years.isNotEmpty() -> years.first()
                    else -> ""
                }
                val roots = if (db != null && activeYear.isNotEmpty()) {
                    db.getChildren(activeYear, 0L)
                } else {
                    emptyList()
                }
                Triple(st, years, activeYear to roots)
            }
            val (st, years, yearRoots) = loaded
            val (activeYear, roots) = yearRoots
            val cache = if (activeYear.isNotEmpty()) mapOf(0L to roots) else emptyMap()
            ui = ui.copy(
                setup = st,
                years = years,
                selectedYear = activeYear,
                childrenCache = cache,
                expandedIds = emptySet(),
                visibleRows = buildVisibleRows(roots, emptySet(), cache),
                highlightNodeId = null
            )
        }
    }

    fun importFile(uri: Uri, targetName: String) {
        if (ui.isImporting) return
        val label = if (targetName == WisStorage.DB_NAME) "Kopiowanie wis.db..." else "Kopiowanie wis_assets.zip..."
        if (targetName == WisStorage.ZIP_NAME) {
            ui = ui.copy(docLoadToken = null, currentDocFile = null, currentDocTitle = null)
        }
        ui = ui.copy(isImporting = true, importLabel = label, importProgress = 0f, importError = null)

        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    storage.copyAndValidate(uri, targetName) { copied, total ->
                        val p = if (total > 0) (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                        val mb = copied / (1024 * 1024)
                        val info = if (total > 0) {
                            "$label ($mb / ${total / (1024 * 1024)} MB)"
                        } else {
                            "$label ($mb MB)"
                        }
                        viewModelScope.launch(Dispatchers.Main) {
                            ui = ui.copy(importLabel = info, importProgress = p)
                        }
                    }
                }
                ui = ui.copy(isImporting = false, importLabel = "", importProgress = null, importError = null)
                refreshDataState()
            } catch (e: Exception) {
                ui = ui.copy(
                    isImporting = false,
                    importLabel = "",
                    importProgress = null,
                    importError = e.message ?: "Błąd importu pliku."
                )
            }
        }
    }

    fun openReimport() { ui = ui.copy(showSetupOverlay = true, importError = null) }
    fun closeReimport() { ui = ui.copy(showSetupOverlay = false, importError = null) }
    fun clearError() { ui = ui.copy(importError = null) }

    fun selectYear(year: String) {
        if (year == ui.selectedYear) return
        prefs.edit().putString(KEY_YEAR, year).apply()
        val db = storage.database ?: return
        viewModelScope.launch {
            val roots = withContext(Dispatchers.IO) { db.getChildren(year, 0L) }
            val cache = mapOf(0L to roots)
            ui = ui.copy(
                selectedYear = year,
                childrenCache = cache,
                expandedIds = emptySet(),
                visibleRows = buildVisibleRows(roots, emptySet(), cache),
                highlightNodeId = null
            )
            if (ui.searchQuery.trim().length >= 2) {
                runSearch(ui.searchQuery, year, ui.searchFullText)
            }
        }
    }

    fun toggleNode(node: TreeNode) {
        if (node.kind == "doc") return
        val expanded = ui.expandedIds.toMutableSet()
        if (!expanded.add(node.id)) {
            expanded.remove(node.id)
            val roots = ui.childrenCache[0L].orEmpty()
            ui = ui.copy(
                expandedIds = expanded,
                visibleRows = buildVisibleRows(roots, expanded, ui.childrenCache)
            )
            return
        }

        val cached = ui.childrenCache[node.id]
        if (cached != null) {
            val roots = ui.childrenCache[0L].orEmpty()
            ui = ui.copy(
                expandedIds = expanded,
                visibleRows = buildVisibleRows(roots, expanded, ui.childrenCache)
            )
            return
        }

        val db = storage.database ?: return
        val yr = ui.selectedYear
        viewModelScope.launch {
            val children = withContext(Dispatchers.IO) { db.getChildren(yr, node.id) }
            if (ui.selectedYear != yr) return@launch
            val newCache = ui.childrenCache + (node.id to children)
            val roots = newCache[0L].orEmpty()
            ui = ui.copy(
                childrenCache = newCache,
                expandedIds = expanded,
                visibleRows = buildVisibleRows(roots, expanded, newCache)
            )
        }
    }

    fun collapseAll() {
        val roots = ui.childrenCache[0L].orEmpty()
        ui = ui.copy(
            expandedIds = emptySet(),
            visibleRows = buildVisibleRows(roots, emptySet(), ui.childrenCache),
            highlightNodeId = null
        )
    }

    fun setDrawerTab(tab: Int) {
        ui = ui.copy(drawerTab = tab)
    }

    fun onSearchChanged(query: String) {
        ui = ui.copy(searchQuery = query)
        searchJob?.cancel()
        if (query.trim().length < 2) {
            ui = ui.copy(searchResults = emptyList(), isSearching = false)
            return
        }
        val yr = ui.selectedYear
        val fullText = ui.searchFullText
        searchJob = viewModelScope.launch {
            delay(220)
            runSearch(query, yr, fullText)
        }
    }

    fun toggleFullText() {
        val next = !ui.searchFullText
        ui = ui.copy(searchFullText = next)
        if (ui.searchQuery.trim().length >= 2) {
            searchJob?.cancel()
            val q = ui.searchQuery
            val yr = ui.selectedYear
            searchJob = viewModelScope.launch { runSearch(q, yr, next) }
        }
    }

    private suspend fun runSearch(query: String, year: String, fullText: Boolean) {
        val db = storage.database ?: return
        ui = ui.copy(isSearching = true)
        val hits = withContext(Dispatchers.IO) {
            db.search(year, query, fullText, limit = 150)
        }
        if (ui.searchQuery == query && ui.selectedYear == year) {
            ui = ui.copy(searchResults = hits, isSearching = false)
        }
    }

    fun openDoc(docFile: String, title: String, yearOverride: String? = null) {
        val yr = yearOverride ?: ui.selectedYear
        if (yearOverride != null && yearOverride != ui.selectedYear && yearOverride in ui.years) {
            selectYear(yearOverride)
        }
        val parts = docFile.split("#", limit = 2)
        val base = parts[0].lowercase()
        val frag = if (parts.size > 1) "#${parts[1]}" else ""
        val url = "$ASSET_HOST_PREFIX$base?y=$yr$frag"
        loadSeq += 1
        ui = ui.copy(
            currentDocFile = base,
            currentDocTitle = title,
            docLoadToken = url to loadSeq
        )
    }

    fun updateTitleFromWebView(url: String?, webTitle: String?) {
        if (url != null && url.contains("/wis/docs/")) {
            val file = url.substringAfter("/wis/docs/").substringBefore("?").substringBefore("#").lowercase()
            val cleanTitle = webTitle?.takeIf { it.isNotBlank() && !it.startsWith("http") }
            if (file.endsWith(".html") || file.endsWith(".htm")) {
                ui = ui.copy(
                    currentDocFile = file,
                    currentDocTitle = cleanTitle ?: ui.currentDocTitle ?: file
                )
            }
        }
    }

    fun openCategoryFromLink(catCode: String) {
        val db = storage.database ?: return
        val yr = ui.selectedYear
        if (yr.isBlank()) return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val chain = db.getAncestorChain(yr, catCode) ?: return@withContext null
                val loaded = mutableMapOf<Long, List<TreeNode>>()
                for (id in chain) {
                    loaded[id] = db.getChildren(yr, id)
                }
                chain to loaded
            } ?: return@launch

            val (chain, loaded) = result
            val newCache = ui.childrenCache + loaded
            val newExpanded = ui.expandedIds + chain
            val roots = newCache[0L].orEmpty()
            ui = ui.copy(
                searchQuery = "",
                searchResults = emptyList(),
                drawerTab = 0,
                childrenCache = newCache,
                expandedIds = newExpanded,
                visibleRows = buildVisibleRows(roots, newExpanded, newCache),
                highlightNodeId = chain.last(),
                pendingScrollToNodeId = chain.last(),
                pendingDrawerOpen = true
            )
        }
    }

    fun consumeDrawerOpen() { ui = ui.copy(pendingDrawerOpen = false) }
    fun consumeScrollTarget() { ui = ui.copy(pendingScrollToNodeId = null) }

    fun isCurrentBookmarked(): Boolean {
        val df = ui.currentDocFile ?: return false
        return ui.bookmarks.any { it.docFile == df && it.year == ui.selectedYear }
    }

    fun toggleBookmark() {
        val df = ui.currentDocFile ?: return
        val yr = ui.selectedYear
        val title = ui.currentDocTitle ?: df
        val existing = ui.bookmarks.indexOfFirst { it.docFile == df && it.year == yr }
        val next = ui.bookmarks.toMutableList()
        if (existing >= 0) next.removeAt(existing) else next.add(0, BookmarkEntry(yr, df, title))
        saveBookmarks(next)
        ui = ui.copy(bookmarks = next)
    }

    private fun buildVisibleRows(
        roots: List<TreeNode>,
        expanded: Set<Long>,
        cache: Map<Long, List<TreeNode>>
    ): List<VisibleTreeRow> {
        val out = mutableListOf<VisibleTreeRow>()
        fun walk(nodes: List<TreeNode>, depth: Int) {
            for (n in nodes) {
                val isExp = expanded.contains(n.id)
                out.add(VisibleTreeRow(n, depth, isExp))
                if (n.kind != "doc" && isExp) {
                    cache[n.id]?.let { walk(it, depth + 1) }
                }
            }
        }
        walk(roots, 0)
        return out
    }

    private fun loadBookmarks(): List<BookmarkEntry> {
        val raw = prefs.getString(KEY_BOOKMARKS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(BookmarkEntry(o.getString("y"), o.getString("d"), o.getString("t")))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveBookmarks(list: List<BookmarkEntry>) {
        val arr = JSONArray()
        for (b in list) {
            arr.put(
                JSONObject()
                    .put("y", b.year)
                    .put("d", b.docFile)
                    .put("t", b.title)
            )
        }
        prefs.edit().putString(KEY_BOOKMARKS, arr.toString()).apply()
    }

    override fun onCleared() {
        storage.closeAll()
        super.onCleared()
    }
}