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
import java.util.Locale
import java.util.zip.ZipFile

class WisViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val PREFS_NAME = "saab_wis_prefs"
        private const val KEY_PROFILE = "active_profile"
        private const val KEY_YEAR = "selected_year"
        private const val KEY_BOOKMARKS = "bookmarks"
        private const val KEY_LANG = "lang"
        private const val KEY_TEXT_SCALE = "text_scale_pct"
        private const val KEY_IMG_SCALE = "img_scale_pct"
        private const val KEY_UI_SCALE = "ui_text_scale_pct"
        private const val KEY_FIT_SCREEN = "fit_to_screen"
        const val ASSET_HOST_PREFIX = "https://appassets.androidplatform.net/wis/docs/"
    }

    private fun yearKey(p: SaabProfile) = "selected_year_${p.id}"
    private fun bookmarksKey(p: SaabProfile) = "bookmarks_${p.id}"

    private val storage = WisStorage(application)
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val childrenCache = mutableMapOf<Long, List<TreeNode>>()
    private var searchJob: Job? = null
    private var ftSearchJob: Job? = null
    private var loadSeq = 0
    private var dataVersion = 0L
    private var importSeq = 0L
    private var ftTreeSeq = 0L
    private var ftNavSeq = 0L
    private var treeRenderSeq = 0L

    var ui by mutableStateOf(WisUiState())
        private set

    init {
        storage.migrateLegacyAndCleanup()
        val profile = SaabProfile.fromId(prefs.getString(KEY_PROFILE, SaabProfile.S93NG.id))
        storage.switchProfile(profile)
        val savedBookmarks = loadBookmarks(profile)
        val savedLang = prefs.getString(KEY_LANG, "en") ?: "en"
        val savedTextScale = prefs.getInt(KEY_TEXT_SCALE, 100).coerceIn(70, 200)
        val savedImgScale = prefs.getInt(KEY_IMG_SCALE, 70).coerceIn(25, 100)
        val savedUiScale = prefs.getInt(KEY_UI_SCALE, 100).coerceIn(85, 130)
        val savedFit = prefs.getBoolean(KEY_FIT_SCREEN, true)
        ui = ui.copy(
            isInitializing = true,
            activeProfile = profile,
            bookmarks = savedBookmarks,
            language = savedLang,
            textScalePercent = savedTextScale,
            imageScalePercent = savedImgScale,
            uiTextScalePercent = savedUiScale,
            fitToScreen = savedFit
        )
        refreshDataState()
    }

    fun zipFile(): ZipFile? = storage.zipFile
    fun ftDatabase(): FaultTraceDatabase? = storage.ftDatabase

    fun switchProfile(profile: SaabProfile) {
        if (ui.isImporting) return
        if (profile == ui.activeProfile && ui.setup.isReady) {
            ui = ui.copy(showSetupOverlay = false)
            return
        }
        dataVersion += 1
        ftTreeSeq += 1
        ftNavSeq += 1
        treeRenderSeq += 1
        searchJob?.cancel()
        ftSearchJob?.cancel()
        prefs.edit().putString(KEY_PROFILE, profile.id).apply()
        childrenCache.clear()

        val statuses = storage.getAllStatuses()
        val targetReady = statuses[profile]?.isReady == true
        ui = ui.copy(
            isInitializing = true,
            activeProfile = profile,
            profileStatuses = statuses,
            showSetupOverlay = !targetReady,
            importError = null,
            searchQuery = "",
            searchResults = emptyList(),
            searchFtResults = emptyList(),
            isSearching = false,
            bookmarks = loadBookmarks(profile),
            currentDocFile = null,
            currentDocTitle = null,
            currentDocTitlePl = null,
            docLoadToken = null,
            showFaultTrace = false,
            ftQuery = "",
            ftResults = emptyList(),
            ftIsSearching = false,
            ftEcmGroups = emptyList(),
            ftExpandedEcms = emptySet(),
            ftDtcByEcm = emptyMap(),
            ftCurrentNode = null,
            ftBackStack = emptyList(),
            ftError = null
        )
        storage.switchProfile(profile)
        refreshDataState()
    }

    private fun refreshDataState() {
        val ver = ++dataVersion
        val profile = ui.activeProfile
        val ftAllYearsSnapshot = ui.ftAllYears
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val allStatuses = storage.getAllStatuses()
                val st = allStatuses[profile] ?: storage.getStatus(profile)
                val ready = storage.openAllIfAvailable()
                val db = if (ready) storage.database else null
                val years = db?.getYears().orEmpty()
                val savedYear = loadSelectedYear(profile)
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
                val ftDb = storage.ftDatabase
                val ftYearInt = if (ftAllYearsSnapshot) null else activeYear.toIntOrNull()
                val ftGroups = if (ftDb != null && st.hasFtDb) {
                    ftDb.getEcmGroups(ftYearInt)
                } else {
                    emptyList()
                }
                LoadedInitial(allStatuses, st, years, activeYear, roots, ftGroups)
            }
            if (ver != dataVersion) return@launch
            childrenCache.clear()
            if (loaded.activeYear.isNotEmpty()) {
                childrenCache[0L] = loaded.roots
            }
            val rows = withContext(Dispatchers.Default) {
                buildVisibleRows(loaded.roots, emptySet(), childrenCache.toMap())
            }
            if (ver != dataVersion) return@launch
            ui = ui.copy(
                isInitializing = false,
                profileStatuses = loaded.allStatuses,
                setup = loaded.status,
                years = loaded.years,
                selectedYear = loaded.activeYear,
                expandedIds = emptySet(),
                visibleRows = rows,
                highlightNodeId = null,
                ftEcmGroups = loaded.ftGroups,
                ftExpandedEcms = emptySet(),
                ftDtcByEcm = emptyMap(),
                ftIsLoadingTree = false
            )
            if (ui.searchQuery.trim().length >= 2 && loaded.activeYear.isNotEmpty()) {
                runSearch(ui.searchQuery, loaded.activeYear, ui.searchFullText)
            }
        }
    }

    private data class LoadedInitial(
        val allStatuses: Map<SaabProfile, SetupStatus>,
        val status: SetupStatus,
        val years: List<String>,
        val activeYear: String,
        val roots: List<TreeNode>,
        val ftGroups: List<FtEcmGroup>
    )

    fun importFile(uri: Uri, slot: WisFileSlot) {
        if (ui.isImporting) return
        val profile = ui.activeProfile
        val fileName = profile.fileName(slot)
        val isPl = ui.language == "pl"
        val myImportSeq = ++importSeq
        dataVersion += 1
        treeRenderSeq += 1
        val label = if (isPl) "Kopiowanie $fileName..." else "Copying $fileName..."

        if (slot == WisFileSlot.DB) {
            searchJob?.cancel()
        }
        if (slot == WisFileSlot.ZIP || slot == WisFileSlot.DB) {
            ui = ui.copy(
                docLoadToken = null,
                currentDocFile = null,
                currentDocTitle = null,
                currentDocTitlePl = null
            )
        }
        if (slot == WisFileSlot.FT_DB) {
            ftSearchJob?.cancel()
            ftNavSeq += 1
            ftTreeSeq += 1
            ui = ui.copy(
                ftCurrentNode = null,
                ftBackStack = emptyList(),
                ftResults = emptyList(),
                searchFtResults = emptyList(),
                ftEcmGroups = emptyList(),
                ftExpandedEcms = emptySet(),
                ftDtcByEcm = emptyMap()
            )
        }
        ui = ui.copy(isImporting = true, importLabel = label, importProgress = 0f, importError = null)

        viewModelScope.launch {
            try {
                val pickedName = withContext(Dispatchers.IO) { storage.queryDisplayName(uri) }
                if (pickedName != null) {
                    val lowerPicked = pickedName.lowercase(Locale.ROOT)
                    val otherModel = SaabProfile.entries.firstOrNull {
                        it != profile && lowerPicked.contains("wis${it.id}")
                    }
                    if (otherModel != null) {
                        throw IllegalArgumentException(
                            if (isPl) "Wybrany plik ($pickedName) wygląda na dane modelu ${otherModel.shortLabel}, a aktywny profil to ${profile.shortLabel}."
                            else "Selected file ($pickedName) appears to belong to ${otherModel.shortLabel}, while active profile is ${profile.shortLabel}."
                        )
                    }
                }
                withContext(Dispatchers.IO) {
                    storage.copyAndValidate(uri, profile, slot) { copied, total ->
                        val p = if (total > 0) (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                        val mb = copied / (1024 * 1024)
                        val info = if (total > 0) {
                            "$label ($mb / ${total / (1024 * 1024)} MB)"
                        } else {
                            "$label ($mb MB)"
                        }
                        viewModelScope.launch(Dispatchers.Main.immediate) {
                            if (ui.isImporting && importSeq == myImportSeq) {
                                ui = ui.copy(importLabel = info, importProgress = p)
                            }
                        }
                    }
                }
                if (importSeq == myImportSeq) {
                    ui = ui.copy(isImporting = false, importLabel = "", importProgress = null, importError = null)
                    refreshDataState()
                }
            } catch (e: Exception) {
                if (importSeq == myImportSeq) {
                    ui = ui.copy(
                        isImporting = false,
                        importLabel = "",
                        importProgress = null,
                        importError = e.message ?: if (isPl) "Błąd importu pliku." else "File import error."
                    )
                }
            }
        }
    }

    fun openReimport() { ui = ui.copy(showSetupOverlay = true, importError = null) }
    fun closeReimport() { ui = ui.copy(showSetupOverlay = false, importError = null) }
    fun clearError() { ui = ui.copy(importError = null) }

    // --- Ustawienia wyświetlania ---

    fun updateTextScale(percent: Int) {
        val clamped = percent.coerceIn(70, 200)
        prefs.edit().putInt(KEY_TEXT_SCALE, clamped).apply()
        ui = ui.copy(textScalePercent = clamped)
    }

    fun updateImageScale(percent: Int) {
        val clamped = percent.coerceIn(25, 100)
        prefs.edit().putInt(KEY_IMG_SCALE, clamped).apply()
        ui = ui.copy(imageScalePercent = clamped)
    }

    fun updateUiTextScale(percent: Int) {
        val clamped = percent.coerceIn(85, 130)
        prefs.edit().putInt(KEY_UI_SCALE, clamped).apply()
        ui = ui.copy(uiTextScalePercent = clamped)
    }

    fun setFitToScreen(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FIT_SCREEN, enabled).apply()
        ui = ui.copy(fitToScreen = enabled)
    }

    fun applyDisplayPreset(textPct: Int, imgPct: Int, uiPct: Int, fit: Boolean) {
        prefs.edit()
            .putInt(KEY_TEXT_SCALE, textPct)
            .putInt(KEY_IMG_SCALE, imgPct)
            .putInt(KEY_UI_SCALE, uiPct)
            .putBoolean(KEY_FIT_SCREEN, fit)
            .apply()
        ui = ui.copy(
            textScalePercent = textPct,
            imageScalePercent = imgPct,
            uiTextScalePercent = uiPct,
            fitToScreen = fit
        )
    }

    fun setLanguage(lang: String) {
        if (lang == ui.language || (lang != "pl" && lang != "en")) return
        prefs.edit().putString(KEY_LANG, lang).apply()
        ui = ui.copy(language = lang)
        reloadFtForCurrentLanguage(lang)
    }

    fun toggleLanguage() {
        val next = if (ui.language == "pl") "en" else "pl"
        setLanguage(next)
    }

    private fun reloadFtForCurrentLanguage(lang: String) {
        val ftDb = storage.ftDatabase ?: return
        val ver = dataVersion

        val curFt = ui.ftCurrentNode
        if (curFt != null) {
            val navSeq = ftNavSeq
            viewModelScope.launch {
                val reloaded = withContext(Dispatchers.IO) {
                    ftDb.getNode(curFt.stepZip, curFt.nodeId, lang)
                }
                if (ver == dataVersion &&
                    navSeq == ftNavSeq &&
                    reloaded != null &&
                    ui.language == lang &&
                    ui.ftCurrentNode?.stepZip == curFt.stepZip &&
                    ui.ftCurrentNode?.nodeId == curFt.nodeId
                ) {
                    ui = ui.copy(ftCurrentNode = reloaded)
                }
            }
        }

        if (ui.ftQuery.trim().length >= 2) {
            ftSearchJob?.cancel()
            val q = ui.ftQuery
            ftSearchJob = viewModelScope.launch {
                runFtSearch(q, lang)
            }
        }

        if (ui.searchQuery.trim().length >= 2 && ui.selectedYear.isNotEmpty()) {
            searchJob?.cancel()
            val q = ui.searchQuery
            val yrStr = ui.selectedYear
            val fullText = ui.searchFullText
            searchJob = viewModelScope.launch {
                runSearch(q, yrStr, fullText, lang)
            }
        }

        val expanded = ui.ftExpandedEcms.toList()
        val yr = if (ui.ftAllYears) null else ui.selectedYear.toIntOrNull()
        val snapshotAllYears = ui.ftAllYears
        val snapshotYear = ui.selectedYear
        if (expanded.isNotEmpty()) {
            val treeSeq = ftTreeSeq
            viewModelScope.launch {
                val reloadedMap = withContext(Dispatchers.IO) {
                    expanded.associateWith { ecm -> ftDb.getDtcByEcm(yr, ecm, lang) }
                }
                if (ver == dataVersion &&
                    treeSeq == ftTreeSeq &&
                    ui.language == lang &&
                    ui.ftAllYears == snapshotAllYears &&
                    ui.selectedYear == snapshotYear
                ) {
                    ui = ui.copy(ftDtcByEcm = reloadedMap)
                }
            }
        } else if (ui.ftDtcByEcm.isNotEmpty()) {
            ui = ui.copy(ftDtcByEcm = emptyMap())
        }
    }

    fun selectYear(year: String) {
        if (year == ui.selectedYear) return
        val ver = ++dataVersion
        treeRenderSeq += 1
        searchJob?.cancel()
        if (!ui.ftAllYears) {
            ftSearchJob?.cancel()
        }
        prefs.edit().putString(yearKey(ui.activeProfile), year).apply()
        val db = storage.database ?: return
        viewModelScope.launch {
            val (roots, rows) = withContext(Dispatchers.IO) {
                val r = db.getChildren(year, 0L)
                val cacheSnapshot = mapOf(0L to r)
                r to buildVisibleRows(r, emptySet(), cacheSnapshot)
            }
            if (ver != dataVersion) return@launch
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
            if (!ui.ftAllYears) {
                reloadFtTree(yearOverride = year)
            }
            if (ui.ftQuery.trim().length >= 2 && !ui.ftAllYears) {
                ftSearchJob?.cancel()
                val q = ui.ftQuery
                val lang = ui.language
                ftSearchJob = viewModelScope.launch { runFtSearch(q, lang) }
            }
        }
    }

    fun toggleNode(node: TreeNode) {
        if (node.kind == "doc") return
        val ver = dataVersion
        val yr = ui.selectedYear
        val roots = childrenCache[0L].orEmpty()

        // Zwinięcie lub rozwinięcie z cache — od razu aktualizujemy expandedIds na Main
        if (node.id in ui.expandedIds) {
            val nextExpanded = ui.expandedIds - node.id
            val renderSeq = ++treeRenderSeq
            val snapshot = childrenCache.toMap()
            ui = ui.copy(expandedIds = nextExpanded)
            viewModelScope.launch {
                val rows = withContext(Dispatchers.Default) {
                    buildVisibleRows(roots, nextExpanded, snapshot)
                }
                if (ver == dataVersion && renderSeq == treeRenderSeq && ui.selectedYear == yr) {
                    ui = ui.copy(visibleRows = rows)
                }
            }
            return
        }

        if (node.id in childrenCache) {
            val nextExpanded = ui.expandedIds + node.id
            val renderSeq = ++treeRenderSeq
            val snapshot = childrenCache.toMap()
            ui = ui.copy(expandedIds = nextExpanded)
            viewModelScope.launch {
                val rows = withContext(Dispatchers.Default) {
                    buildVisibleRows(roots, nextExpanded, snapshot)
                }
                if (ver == dataVersion && renderSeq == treeRenderSeq && ui.selectedYear == yr) {
                    ui = ui.copy(visibleRows = rows)
                }
            }
            return
        }

        // Brak w cache: NIE mutujemy expandedIds przed withContext(Dispatchers.IO)
        val db = storage.database ?: return
        viewModelScope.launch {
            val children = withContext(Dispatchers.IO) { db.getChildren(yr, node.id) }
            if (ver != dataVersion || ui.selectedYear != yr) return@launch
            childrenCache[node.id] = children
            val nextExpanded = ui.expandedIds + node.id
            val renderSeq = ++treeRenderSeq
            val snapshot = childrenCache.toMap()
            ui = ui.copy(expandedIds = nextExpanded)
            val rows = withContext(Dispatchers.Default) {
                buildVisibleRows(roots, nextExpanded, snapshot)
            }
            if (ver == dataVersion && renderSeq == treeRenderSeq && ui.selectedYear == yr) {
                ui = ui.copy(visibleRows = rows)
            }
        }
    }

    fun collapseAll() {
        val ver = dataVersion
        val yr = ui.selectedYear
        val renderSeq = ++treeRenderSeq
        val roots = childrenCache[0L].orEmpty()
        ui = ui.copy(expandedIds = emptySet(), highlightNodeId = null)
        viewModelScope.launch {
            val rows = withContext(Dispatchers.Default) {
                buildVisibleRows(roots, emptySet(), emptyMap())
            }
            if (ver == dataVersion && renderSeq == treeRenderSeq && ui.selectedYear == yr) {
                ui = ui.copy(visibleRows = rows)
            }
        }
    }

    fun expandTopLevel() {
        val db = storage.database ?: return
        val ver = dataVersion
        val yr = ui.selectedYear
        val roots = childrenCache[0L].orEmpty()
        if (roots.isEmpty()) return
        val branchRoots = roots.filter { it.kind != "doc" }
        val missing = branchRoots.filter { it.id !in childrenCache }
        viewModelScope.launch {
            val loaded = if (missing.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    missing.associate { it.id to db.getChildren(yr, it.id) }
                }
            } else {
                emptyMap()
            }
            if (ver != dataVersion || ui.selectedYear != yr) return@launch
            childrenCache.putAll(loaded)
            val nextExpanded = ui.expandedIds + branchRoots.map { it.id }
            val renderSeq = ++treeRenderSeq
            val snapshot = childrenCache.toMap()
            ui = ui.copy(expandedIds = nextExpanded)
            val rows = withContext(Dispatchers.Default) {
                buildVisibleRows(roots, nextExpanded, snapshot)
            }
            if (ver == dataVersion && renderSeq == treeRenderSeq && ui.selectedYear == yr) {
                ui = ui.copy(visibleRows = rows)
            }
        }
    }

    fun setDrawerTab(tab: Int) {
        ui = ui.copy(drawerTab = tab)
    }

    fun onSearchChanged(query: String) {
        ui = ui.copy(searchQuery = query)
        searchJob?.cancel()
        if (query.trim().length < 2) {
            ui = ui.copy(
                searchResults = emptyList(),
                searchFtResults = emptyList(),
                isSearching = false
            )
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

    private suspend fun runSearch(
        query: String,
        year: String,
        fullText: Boolean,
        lang: String = ui.language
    ) {
        val db = storage.database ?: return
        val ftDb = storage.ftDatabase
        val ver = dataVersion
        ui = ui.copy(isSearching = true)
        val (hits, ftHits) = withContext(Dispatchers.IO) {
            val docHits = db.search(year, query, fullText, limit = 150)
            val yrInt = year.toIntOrNull()
            val dtcHits = if (ftDb != null && yrInt != null) {
                ftDb.searchDtc(yrInt, query, lang, limit = 50)
            } else {
                emptyList()
            }
            docHits to dtcHits
        }
        if (ver == dataVersion &&
            ui.searchQuery == query &&
            ui.selectedYear == year &&
            ui.searchFullText == fullText &&
            ui.language == lang
        ) {
            ui = ui.copy(
                searchResults = hits,
                searchFtResults = ftHits,
                isSearching = false
            )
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
        val ver = dataVersion
        val parts = docFile.split("#", limit = 2)
        val base = parts[0].lowercase(Locale.ROOT)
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
                if (pair != null && ver == dataVersion && seq == loadSeq && ui.currentDocFile == base) {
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
            val file = url.substringAfter("/wis/docs/").substringBefore("?").substringBefore("#").lowercase(Locale.ROOT)
            val cleanTitle = webTitle?.takeIf { it.isNotBlank() && !it.startsWith("http") }
                ?.let { TextSanitizer.fixMojibake(it) }
            if (file.endsWith(".html") || file.endsWith(".htm")) {
                if (file == ui.currentDocFile) {
                    if (ui.currentDocTitle.isNullOrBlank()) {
                        ui = ui.copy(currentDocTitle = cleanTitle ?: file)
                    }
                    return
                }
                val ver = dataVersion
                val yr = ui.selectedYear
                ui = ui.copy(
                    currentDocFile = file,
                    currentDocTitle = cleanTitle ?: file,
                    currentDocTitlePl = null
                )
                val db = storage.database ?: return
                viewModelScope.launch {
                    val pair = withContext(Dispatchers.IO) { db.getDocTitles(yr, file) }
                    if (pair != null && ver == dataVersion && ui.currentDocFile == file) {
                        val (en, pl) = pair
                        ui = ui.copy(
                            currentDocTitle = en.ifBlank { ui.currentDocTitle },
                            currentDocTitlePl = pl.ifBlank { ui.currentDocTitlePl }
                        )
                    }
                }
            }
        }
    }

    fun openCategoryFromLink(catCode: String) {
        val db = storage.database ?: return
        val ver = dataVersion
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
            if (ver != dataVersion || ui.selectedYear != yr) return@launch

            val (chain, loaded) = result
            childrenCache.putAll(loaded)
            val newExpanded = ui.expandedIds + chain
            val renderSeq = ++treeRenderSeq
            val roots = childrenCache[0L].orEmpty()
            val snapshot = childrenCache.toMap()
            val rows = withContext(Dispatchers.Default) {
                buildVisibleRows(roots, newExpanded, snapshot)
            }
            if (ver != dataVersion || renderSeq != treeRenderSeq || ui.selectedYear != yr) return@launch
            ui = ui.copy(
                searchQuery = "",
                searchResults = emptyList(),
                searchFtResults = emptyList(),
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
        if (ui.ftEcmGroups.isEmpty()) {
            reloadFtTree()
        }
    }

    fun closeFaultTrace() {
        ui = ui.copy(showFaultTrace = false, ftError = null)
    }

    fun toggleFtAllYears() {
        val nextAll = !ui.ftAllYears
        ui = ui.copy(ftAllYears = nextAll, ftError = null)
        reloadFtTree(allYearsOverride = nextAll)
        if (ui.ftQuery.trim().length >= 2) {
            ftSearchJob?.cancel()
            val q = ui.ftQuery
            val lang = ui.language
            ftSearchJob = viewModelScope.launch { runFtSearch(q, lang) }
        }
    }

    private fun reloadFtTree(
        yearOverride: String? = null,
        allYearsOverride: Boolean? = null
    ) {
        val ftDb = storage.ftDatabase ?: return
        val ver = dataVersion
        val seq = ++ftTreeSeq
        val useAll = allYearsOverride ?: ui.ftAllYears
        val yr = if (useAll) null else (yearOverride ?: ui.selectedYear).toIntOrNull()
        ui = ui.copy(ftIsLoadingTree = true, ftExpandedEcms = emptySet(), ftDtcByEcm = emptyMap())
        viewModelScope.launch {
            val groups = withContext(Dispatchers.IO) {
                ftDb.getEcmGroups(yr)
            }
            if (ver == dataVersion && seq == ftTreeSeq) {
                ui = ui.copy(ftEcmGroups = groups, ftIsLoadingTree = false)
            }
        }
    }

    fun toggleFtEcm(ecmName: String) {
        val currentExpanded = ui.ftExpandedEcms.toMutableSet()
        if (!currentExpanded.add(ecmName)) {
            currentExpanded.remove(ecmName)
            ui = ui.copy(ftExpandedEcms = currentExpanded)
            return
        }

        if (ui.ftDtcByEcm.containsKey(ecmName)) {
            ui = ui.copy(ftExpandedEcms = currentExpanded)
            return
        }

        val ftDb = storage.ftDatabase ?: return
        val ver = dataVersion
        val treeSeq = ftTreeSeq
        val yr = if (ui.ftAllYears) null else ui.selectedYear.toIntOrNull()
        val lang = ui.language
        val snapshotAllYears = ui.ftAllYears
        val snapshotYear = ui.selectedYear
        ui = ui.copy(ftExpandedEcms = currentExpanded)
        viewModelScope.launch {
            val dtcs = withContext(Dispatchers.IO) {
                ftDb.getDtcByEcm(yr, ecmName, lang)
            }
            if (ver == dataVersion &&
                treeSeq == ftTreeSeq &&
                ui.ftAllYears == snapshotAllYears &&
                ui.selectedYear == snapshotYear &&
                ui.language == lang
            ) {
                ui = ui.copy(ftDtcByEcm = ui.ftDtcByEcm + (ecmName to dtcs))
            }
        }
    }

    fun collapseAllFtEcms() {
        ui = ui.copy(ftExpandedEcms = emptySet())
    }

    fun expandAllFtEcms() {
        val ftDb = storage.ftDatabase ?: return
        val groups = ui.ftEcmGroups
        if (groups.isEmpty()) return
        val ver = dataVersion
        val treeSeq = ftTreeSeq
        val yr = if (ui.ftAllYears) null else ui.selectedYear.toIntOrNull()
        val lang = ui.language
        val snapshotAllYears = ui.ftAllYears
        val snapshotYear = ui.selectedYear
        val missing = groups.map { it.ecmName }.filter { it !in ui.ftDtcByEcm }
        if (missing.isEmpty()) {
            ui = ui.copy(ftExpandedEcms = groups.map { it.ecmName }.toSet())
            return
        }
        ui = ui.copy(ftIsLoadingTree = true)
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                missing.associateWith { ecm -> ftDb.getDtcByEcm(yr, ecm, lang) }
            }
            if (ver == dataVersion &&
                treeSeq == ftTreeSeq &&
                ui.ftAllYears == snapshotAllYears &&
                ui.selectedYear == snapshotYear &&
                ui.language == lang
            ) {
                ui = ui.copy(
                    ftDtcByEcm = ui.ftDtcByEcm + loaded,
                    ftExpandedEcms = groups.map { it.ecmName }.toSet(),
                    ftIsLoadingTree = false
                )
            }
        }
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
        val ver = dataVersion
        val useAll = ui.ftAllYears
        val yrStr = ui.selectedYear
        val yr = if (useAll) null else yrStr.toIntOrNull()
        ui = ui.copy(ftIsSearching = true)
        val hits = withContext(Dispatchers.IO) {
            ftDb.searchDtc(yr, query, lang, limit = 100)
        }
        if (ver == dataVersion &&
            ui.ftQuery == query &&
            ui.language == lang &&
            ui.ftAllYears == useAll &&
            ui.selectedYear == yrStr
        ) {
            ui = ui.copy(ftResults = hits, ftIsSearching = false)
        }
    }

    fun startFtEntry(entryId: String, openScreen: Boolean = false) {
        val ftDb = storage.ftDatabase ?: return
        val ver = dataVersion
        val seq = ++ftNavSeq
        val lang = ui.language
        val isPl = lang == "pl"
        if (openScreen && ui.ftEcmGroups.isEmpty()) {
            reloadFtTree()
        }
        viewModelScope.launch {
            val node = withContext(Dispatchers.IO) {
                val target = ftDb.getEntryTarget(entryId) ?: return@withContext null
                ftDb.getNode(target.first, target.second, lang)
            }
            if (ver != dataVersion || seq != ftNavSeq) return@launch
            val showFt = ui.showFaultTrace || openScreen
            if (node == null) {
                ui = ui.copy(
                    showFaultTrace = showFt,
                    ftError = if (isPl) "Procedura niedostępna w danych WIS." else "Procedure unavailable in WIS data."
                )
            } else {
                ui = ui.copy(
                    showFaultTrace = showFt,
                    ftCurrentNode = node,
                    ftBackStack = emptyList(),
                    ftError = null
                )
            }
        }
    }

    fun openFtStep(stepZip: String, nodeId: String) {
        val ftDb = storage.ftDatabase ?: return
        val ver = dataVersion
        val seq = ++ftNavSeq
        val lang = ui.language
        val isPl = lang == "pl"
        val prev = ui.ftCurrentNode
        viewModelScope.launch {
            val node = withContext(Dispatchers.IO) {
                ftDb.getNode(stepZip, nodeId, lang)
            }
            if (ver != dataVersion || seq != ftNavSeq) return@launch
            if (node == null) {
                ui = ui.copy(
                    ftError = if (isPl) "Krok niedostępny w danych WIS." else "Step unavailable in WIS data."
                )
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
            ftResetToSearch()
            return
        }
        val (prevStep, prevNode) = stack.last()
        val nextStack = stack.dropLast(1)
        val ftDb = storage.ftDatabase ?: return
        val ver = dataVersion
        val seq = ++ftNavSeq
        val lang = ui.language
        viewModelScope.launch {
            val node = withContext(Dispatchers.IO) {
                ftDb.getNode(prevStep, prevNode, lang)
            }
            if (ver != dataVersion || seq != ftNavSeq) return@launch
            ui = ui.copy(ftCurrentNode = node, ftBackStack = nextStack, ftError = null)
        }
    }

    fun ftResetToSearch() {
        ftNavSeq += 1
        ui = ui.copy(ftCurrentNode = null, ftBackStack = emptyList(), ftError = null)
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
        saveBookmarks(ui.activeProfile, next)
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

    private fun loadSelectedYear(profile: SaabProfile): String? {
        val key = yearKey(profile)
        return prefs.getString(key, null)
            ?: if (profile == SaabProfile.S93NG) prefs.getString(KEY_YEAR, null) else null
    }

    private fun loadBookmarks(profile: SaabProfile): List<BookmarkEntry> {
        val raw = prefs.getString(bookmarksKey(profile), null)
            ?: (if (profile == SaabProfile.S93NG) prefs.getString(KEY_BOOKMARKS, null) else null)
            ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        BookmarkEntry(
                            year = o.getString("y"),
                            docFile = o.getString("d"),
                            title = TextSanitizer.fixMojibake(o.getString("t")),
                            titlePl = TextSanitizer.fixMojibake(o.optString("t_pl", ""))
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveBookmarks(profile: SaabProfile, list: List<BookmarkEntry>) {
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
        prefs.edit().putString(bookmarksKey(profile), arr.toString()).apply()
    }

    override fun onCleared() {
        storage.closeAll()
        super.onCleared()
    }
}