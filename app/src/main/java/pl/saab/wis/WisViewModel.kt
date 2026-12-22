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
        private const val KEY_LANG = "lang"
        const val ASSET_HOST_PREFIX = "https://appassets.androidplatform.net/wis/docs/"
    }

    private val storage = WisStorage(application)
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val childrenCache = mutableMapOf<Long, List<TreeNode>>()
    private var searchJob: Job? = null
    private var ftSearchJob: Job? = null
    private var loadSeq = 0

    var ui by mutableStateOf(WisUiState())
        private set

    init {
        val savedBookmarks = loadBookmarks()
        val savedLang = prefs.getString(KEY_LANG, "en") ?: "en"
        ui = ui.copy(bookmarks = savedBookmarks, language = savedLang)
        refreshDataState()
    }

    fun zipFile(): ZipFile? = storage.zipFile
    fun ftDatabase(): FaultTraceDatabase? = storage.ftDatabase

    private fun refreshDataState() {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val st = storage.getStatus()
                val ready = storage.openAllIfAvailable()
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
            childrenCache.clear()
            if (activeYear.isNotEmpty()) {
                childrenCache[0L] = roots
            }
            val rows = withContext(Dispatchers.Default) {
                buildVisibleRows(roots, emptySet(), childrenCache)
            }
            ui = ui.copy(
                setup = st,
                years = years,
                selectedYear = activeYear,
                expandedIds = emptySet(),
                visibleRows = rows,
                highlightNodeId = null
            )
            if (ui.searchQuery.trim().length >= 2 && activeYear.isNotEmpty()) {
                runSearch(ui.searchQuery, activeYear, ui.searchFullText)
            }
        }
    }

    fun importFile(uri: Uri, targetName: String) {
        if (ui.isImporting) return
        val label = when (targetName) {
            WisStorage.DB_NAME -> "Kopiowanie wis.db..."
            WisStorage.ZIP_NAME -> "Kopiowanie wis_assets.zip..."
            else -> "Kopiowanie wis_ft.db..."
        }
        if (targetName == WisStorage.ZIP_NAME) {
            ui = ui.copy(
                docLoadToken = null,
                currentDocFile = null,
                currentDocTitle = null,
                currentDocTitlePl = null
            )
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

    fun toggleLanguage() {
        val next = if (ui.language == "pl") "en" else "pl"
        prefs.edit().putString(KEY_LANG, next).apply()
        // Drzewko, wyniki wyszukiwania, ulubione i tytul w TopBar przelaczaja sie od razu w pamieci.
        ui = ui.copy(language = next)

        val curFt = ui.ftCurrentNode
        val ftDb = storage.ftDatabase
        if (curFt != null && ftDb != null) {
            viewModelScope.launch {
                val reloaded = withContext(Dispatchers.IO) {
                    ftDb.getNode(curFt.stepZip, curFt.nodeId, next)
                }
                if (reloaded != null && ui.language == next && ui.ftCurrentNode?.nodeId == curFt.nodeId) {
                    ui = ui.copy(ftCurrentNode = reloaded)
                }
            }
        }
        if (ui.showFaultTrace && ui.ftQuery.trim().length >= 2 && ftDb != null) {
            ftSearchJob?.cancel()
            val q = ui.ftQuery
            ftSearchJob = viewModelScope.launch {
                runFtSearch(q, next)
            }
        }
    }

    fun selectYear(year: String) {
        if (year == ui.selectedYear) return
        prefs.edit().putString(KEY_YEAR, year).apply()
        val db = storage.database ?: return
        viewModelScope.launch {
            val (roots, rows) = withContext(Dispatchers.IO) {
                val r = db.getChildren(year, 0L)
                val cacheSnapshot = mapOf(0L to r)
                r to buildVisibleRows(r, emptySet(), cacheSnapshot)
            }
            childrenCache.clear()
            childrenCache[0L] = roots
            ui = ui.copy(
                selectedYear = year,
                expandedIds = emptySet(),
                visibleRows = rows,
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
            val roots = childrenCache[0L].orEmpty()
            val snapshot = childrenCache.toMap()
            viewModelScope.launch {
                val rows = withContext(Dispatchers.Default) {
                    buildVisibleRows(roots, expanded, snapshot)
                }
                ui = ui.copy(expandedIds = expanded, visibleRows = rows)
            }
            return
        }

        val cached = childrenCache[node.id]
        if (cached != null) {
            val roots = childrenCache[0L].orEmpty()
            val snapshot = childrenCache.toMap()
            viewModelScope.launch {
                val rows = withContext(Dispatchers.Default) {
                    buildVisibleRows(roots, expanded, snapshot)
                }
                ui = ui.copy(expandedIds = expanded, visibleRows = rows)
            }
            return
        }

        val db = storage.database ?: return
        val yr = ui.selectedYear
        val roots = childrenCache[0L].orEmpty()
        viewModelScope.launch {
            val children = withContext(Dispatchers.IO) { db.getChildren(yr, node.id) }
            if (ui.selectedYear != yr) return@launch
            childrenCache[node.id] = children
            val snapshot = childrenCache.toMap()
            val rows = withContext(Dispatchers.Default) {
                buildVisibleRows(roots, expanded, snapshot)
            }
            ui = ui.copy(expandedIds = expanded, visibleRows = rows)
        }
    }

    fun collapseAll() {
        val roots = childrenCache[0L].orEmpty()
        viewModelScope.launch {
            val rows = withContext(Dispatchers.Default) {
                buildVisibleRows(roots, emptySet(), emptyMap())
            }
            ui = ui.copy(
                expandedIds = emptySet(),
                visibleRows = rows,
                highlightNodeId = null
            )
        }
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

    fun openDoc(
        docFile: String,
        title: String,
        yearOverride: String? = null,
        titlePl: String = ""
    ) {
        val yr = yearOverride ?: ui.selectedYear
        if (yearOverride != null && yearOverride != ui.selectedYear && yearOverride in ui.years) {
            selectYear(yearOverride)
        }
        val parts = docFile.split("#", limit = 2)
        val base = parts[0].lowercase()
        val frag = if (parts.size > 1) "#${parts[1]}" else ""
        val url = "$ASSET_HOST_PREFIX$base?y=$yr$frag"
        loadSeq += 1
        val seq = loadSeq
        ui = ui.copy(
            showFaultTrace = false,
            currentDocFile = base,
            currentDocTitle = title,
            currentDocTitlePl = titlePl.ifBlank { null },
            docLoadToken = url to seq
        )
        if (titlePl.isBlank()) {
            val db = storage.database ?: return
            viewModelScope.launch {
                val pair = withContext(Dispatchers.IO) { db.getDocTitles(yr, base) }
                if (pair != null && ui.currentDocFile == base) {
                    val (en, pl) = pair
                    ui = ui.copy(
                        currentDocTitle = en.ifBlank { ui.currentDocTitle },
                        currentDocTitlePl = pl.ifBlank { ui.currentDocTitlePl }
                    )
                }
            }
        }
    }

    fun updateTitleFromWebView(url: String?, webTitle: String?) {
        if (url != null && url.contains("/wis/docs/")) {
            val file = url.substringAfter("/wis/docs/").substringBefore("?").substringBefore("#").lowercase()
            val cleanTitle = webTitle?.takeIf { it.isNotBlank() && !it.startsWith("http") }
            if (file.endsWith(".html") || file.endsWith(".htm")) {
                if (file == ui.currentDocFile) {
                    if (ui.currentDocTitle.isNullOrBlank()) {
                        ui = ui.copy(currentDocTitle = cleanTitle ?: file)
                    }
                    return
                }
                val yr = ui.selectedYear
                ui = ui.copy(
                    currentDocFile = file,
                    currentDocTitle = cleanTitle ?: file,
                    currentDocTitlePl = null
                )
                val db = storage.database ?: return
                viewModelScope.launch {
                    val pair = withContext(Dispatchers.IO) { db.getDocTitles(yr, file) }
                    if (pair != null && ui.currentDocFile == file) {
                        val (en, pl) = pair
                        ui = ui.copy(
                            currentDocTitle = en.ifBlank { ui.currentDocTitle },
                            currentDocTitlePl = pl.ifBlank { null }
                        )
                    }
                }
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
            childrenCache.putAll(loaded)
            val newExpanded = ui.expandedIds + chain
            val roots = childrenCache[0L].orEmpty()
            val snapshot = childrenCache.toMap()
            val rows = withContext(Dispatchers.Default) {
                buildVisibleRows(roots, newExpanded, snapshot)
            }
            ui = ui.copy(
                searchQuery = "",
                searchResults = emptyList(),
                drawerTab = 0,
                expandedIds = newExpanded,
                visibleRows = rows,
                highlightNodeId = chain.last(),
                pendingScrollToNodeId = chain.last(),
                pendingDrawerOpen = true
            )
        }
    }

    fun consumeDrawerOpen() { ui = ui.copy(pendingDrawerOpen = false) }
    fun consumeScrollTarget() { ui = ui.copy(pendingScrollToNodeId = null) }

    // --- FaultTrace ---

    fun openFaultTrace() {
        if (!ui.setup.hasFtDb) {
            ui = ui.copy(showSetupOverlay = true)
            return
        }
        ui = ui.copy(showFaultTrace = true, ftError = null)
    }

    fun closeFaultTrace() {
        ui = ui.copy(showFaultTrace = false, ftError = null)
    }

    fun onFtSearchChanged(query: String) {
        ui = ui.copy(ftQuery = query, ftError = null)
        ftSearchJob?.cancel()
        if (query.trim().length < 2) {
            ui = ui.copy(ftResults = emptyList(), ftIsSearching = false)
            return
        }
        val lang = ui.language
        ftSearchJob = viewModelScope.launch {
            delay(200)
            runFtSearch(query, lang)
        }
    }

    private suspend fun runFtSearch(query: String, lang: String) {
        val ftDb = storage.ftDatabase ?: return
        val yr = ui.selectedYear.toIntOrNull()
        ui = ui.copy(ftIsSearching = true)
        val hits = withContext(Dispatchers.IO) {
            ftDb.searchDtc(yr, query, lang, limit = 100)
        }
        if (ui.ftQuery == query && ui.language == lang) {
            ui = ui.copy(ftResults = hits, ftIsSearching = false)
        }
    }

    fun startFtEntry(entryId: String) {
        val ftDb = storage.ftDatabase ?: return
        val lang = ui.language
        viewModelScope.launch {
            val node = withContext(Dispatchers.IO) {
                val target = ftDb.getEntryTarget(entryId) ?: return@withContext null
                ftDb.getNode(target.first, target.second, lang)
            }
            if (node == null) {
                ui = ui.copy(ftError = "Procedura niedostępna w danych WIS.")
            } else {
                ui = ui.copy(ftCurrentNode = node, ftBackStack = emptyList(), ftError = null)
            }
        }
    }

    fun openFtStep(stepZip: String, nodeId: String) {
        val ftDb = storage.ftDatabase ?: return
        val lang = ui.language
        val prev = ui.ftCurrentNode
        viewModelScope.launch {
            val node = withContext(Dispatchers.IO) {
                ftDb.getNode(stepZip, nodeId, lang)
            }
            if (node == null) {
                ui = ui.copy(ftError = "Krok niedostępny w danych WIS.")
            } else {
                val stack = if (prev != null) {
                    ui.ftBackStack + (prev.stepZip to prev.nodeId)
                } else {
                    ui.ftBackStack
                }
                ui = ui.copy(ftCurrentNode = node, ftBackStack = stack, ftError = null)
            }
        }
    }

    fun ftGoBack() {
        val stack = ui.ftBackStack
        if (stack.isEmpty()) {
            ui = ui.copy(ftCurrentNode = null, ftError = null)
            return
        }
        val (prevStep, prevNode) = stack.last()
        val nextStack = stack.dropLast(1)
        val ftDb = storage.ftDatabase ?: return
        val lang = ui.language
        viewModelScope.launch {
            val node = withContext(Dispatchers.IO) {
                ftDb.getNode(prevStep, prevNode, lang)
            }
            ui = ui.copy(ftCurrentNode = node, ftBackStack = nextStack, ftError = null)
        }
    }

    fun isCurrentBookmarked(): Boolean {
        val df = ui.currentDocFile ?: return false
        return ui.bookmarks.any { it.docFile == df && it.year == ui.selectedYear }
    }

    fun toggleBookmark() {
        val df = ui.currentDocFile ?: return
        val yr = ui.selectedYear
        val title = ui.currentDocTitle ?: df
        val titlePl = ui.currentDocTitlePl ?: ""
        val existing = ui.bookmarks.indexOfFirst { it.docFile == df && it.year == yr }
        val next = ui.bookmarks.toMutableList()
        if (existing >= 0) next.removeAt(existing) else next.add(0, BookmarkEntry(yr, df, title, titlePl))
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
                    add(
                        BookmarkEntry(
                            year = o.getString("y"),
                            docFile = o.getString("d"),
                            title = o.getString("t"),
                            titlePl = o.optString("t_pl", "")
                        )
                    )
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
                    .put("t_pl", b.titlePl)
            )
        }
        prefs.edit().putString(KEY_BOOKMARKS, arr.toString()).apply()
    }

    override fun onCleared() {
        storage.closeAll()
        super.onCleared()
    }
}
