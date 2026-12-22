package pl.saab.wis

data class TreeNode(
    val id: Long,
    val parentId: Long,
    val kind: String, // "section" | "group" | "doc"
    val code: String?,
    val title: String,
    val titlePl: String = "",
    val docFile: String?,
    val docCount: Int
) {
    fun displayTitle(lang: String): String =
        if (lang == "pl" && titlePl.isNotBlank()) titlePl else title
}

data class VisibleTreeRow(
    val node: TreeNode,
    val depth: Int,
    val isExpanded: Boolean
)

data class SearchHit(
    val docFile: String,
    val title: String,
    val crumb: String,
    val titlePl: String = "",
    val crumbPl: String = ""
) {
    fun displayTitle(lang: String): String =
        if (lang == "pl" && titlePl.isNotBlank()) titlePl else title

    fun displayCrumb(lang: String): String =
        if (lang == "pl" && crumbPl.isNotBlank()) crumbPl else crumb
}

data class BookmarkEntry(
    val year: String,
    val docFile: String,
    val title: String,
    val titlePl: String = ""
) {
    fun displayTitle(lang: String): String =
        if (lang == "pl" && titlePl.isNotBlank()) titlePl else title
}

data class FtEcmGroup(
    val ecmName: String,
    val count: Int
)

data class FtDtcHit(
    val modelYear: Int,
    val ecmName: String,
    val dtcRaw: String,
    val symptom: String,
    val stepZip: String,
    val entryId: String,
    val resolveStatus: String
)

data class FtEdge(
    val label: String,
    val cmd: String,
    val toStep: String,
    val toNode: String,
    val resolveStatus: String
)

data class FtNodeDetail(
    val stepZip: String,
    val nodeId: String,
    val title: String,
    val bodyText: String,
    val bodyHtml: String,
    val question: String,
    val edges: List<FtEdge>,
    val assets: List<String>
)

data class SetupStatus(
    val hasDb: Boolean = false,
    val hasZip: Boolean = false,
    val hasFtDb: Boolean = false,
    val dbSizeMb: Long = 0,
    val zipSizeMb: Long = 0,
    val ftDbSizeMb: Long = 0
) {
    val isReady: Boolean get() = hasDb && hasZip
}

data class WisUiState(
    val isInitializing: Boolean = true,
    val setup: SetupStatus = SetupStatus(),
    val showSetupOverlay: Boolean = false,
    val isImporting: Boolean = false,
    val importLabel: String = "",
    val importProgress: Float? = null,
    val importError: String? = null,
    val language: String = "en",
    // Ustawienia wyświetlania
    val textScalePercent: Int = 100,
    val imageScalePercent: Int = 70,
    val uiTextScalePercent: Int = 100,
    val fitToScreen: Boolean = true,
    // Dane drzewa WIS
    val years: List<String> = emptyList(),
    val selectedYear: String = "",
    val expandedIds: Set<Long> = emptySet(),
    val visibleRows: List<VisibleTreeRow> = emptyList(),
    val highlightNodeId: Long? = null,
    val searchQuery: String = "",
    val searchFullText: Boolean = true,
    val searchResults: List<SearchHit> = emptyList(),
    val searchFtResults: List<FtDtcHit> = emptyList(),
    val isSearching: Boolean = false,
    val drawerTab: Int = 0, // 0 = drzewko, 1 = ulubione
    val bookmarks: List<BookmarkEntry> = emptyList(),
    val currentDocFile: String? = null,
    val currentDocTitle: String? = null,
    val currentDocTitlePl: String? = null,
    val docLoadToken: Pair<String, Int>? = null,
    val pendingDrawerOpen: Boolean = false,
    val pendingScrollToNodeId: Long? = null,
    // FaultTrace
    val showFaultTrace: Boolean = false,
    val ftAllYears: Boolean = false,
    val ftQuery: String = "",
    val ftResults: List<FtDtcHit> = emptyList(),
    val ftIsSearching: Boolean = false,
    val ftEcmGroups: List<FtEcmGroup> = emptyList(),
    val ftExpandedEcms: Set<String> = emptySet(),
    val ftDtcByEcm: Map<String, List<FtDtcHit>> = emptyMap(),
    val ftIsLoadingTree: Boolean = false,
    val ftCurrentNode: FtNodeDetail? = null,
    val ftBackStack: List<Pair<String, String>> = emptyList(),
    val ftError: String? = null,
    val activeProfile: SaabProfile = SaabProfile.S93NG,
    val profileStatuses: Map<SaabProfile, SetupStatus> = emptyMap()
) {
    fun displayCurrentDocTitle(): String? = when {
        language == "pl" && !currentDocTitlePl.isNullOrBlank() -> currentDocTitlePl
        else -> currentDocTitle
    }
}

enum class SaabProfile(
    val id: String,
    val shortLabel: String,
    val displayName: String
) {
    S92X("92x", "9-2X", "Saab 9-2X WIS"),
    S93OG("93og", "9-3 OG", "Saab 9-3 OG WIS"),
    S93NG("93ng", "9-3 NG", "Saab 9-3 NG WIS"),
    S94X("94x", "9-4X", "Saab 9-4X WIS"),
    S95OG("95og", "9-5 OG", "Saab 9-5 OG WIS"),
    S95NG("95ng", "9-5 NG", "Saab 9-5 NG WIS"),
    S900("900", "900", "Saab 900 WIS");

    val dbName: String get() = "wis${id}.db"
    val zipName: String get() = "wis${id}_assets.zip"
    val ftDbName: String get() = "wis${id}_ft.db"

    fun fileName(slot: WisFileSlot): String = when (slot) {
        WisFileSlot.DB -> dbName
        WisFileSlot.ZIP -> zipName
        WisFileSlot.FT_DB -> ftDbName
    }

    companion object {
        fun fromId(id: String?): SaabProfile =
            entries.firstOrNull { it.id == id } ?: S93NG
    }
}

enum class WisFileSlot { DB, ZIP, FT_DB }