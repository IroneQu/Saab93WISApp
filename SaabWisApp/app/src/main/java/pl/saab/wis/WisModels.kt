package pl.saab.wis

data class TreeNode(
    val id: Long,
    val parentId: Long,
    val kind: String, // "section" | "group" | "doc"
    val code: String?,
    val title: String,
    val docFile: String?,
    val docCount: Int
)

data class VisibleTreeRow(
    val node: TreeNode,
    val depth: Int,
    val isExpanded: Boolean
)

data class SearchHit(
    val docFile: String,
    val title: String,
    val crumb: String
)

data class BookmarkEntry(
    val year: String,
    val docFile: String,
    val title: String
)

data class SetupStatus(
    val hasDb: Boolean = false,
    val hasZip: Boolean = false,
    val dbSizeMb: Long = 0,
    val zipSizeMb: Long = 0
) {
    val isReady: Boolean get() = hasDb && hasZip
}

data class WisUiState(
    val setup: SetupStatus = SetupStatus(),
    val showSetupOverlay: Boolean = false,
    val isImporting: Boolean = false,
    val importLabel: String = "",
    val importProgress: Float? = null,
    val importError: String? = null,
    val years: List<String> = emptyList(),
    val selectedYear: String = "",
    val childrenCache: Map<Long, List<TreeNode>> = emptyMap(),
    val expandedIds: Set<Long> = emptySet(),
    val visibleRows: List<VisibleTreeRow> = emptyList(),
    val highlightNodeId: Long? = null,
    val searchQuery: String = "",
    val searchFullText: Boolean = true,
    val searchResults: List<SearchHit> = emptyList(),
    val isSearching: Boolean = false,
    val drawerTab: Int = 0, // 0 = drzewko, 1 = ulubione
    val bookmarks: List<BookmarkEntry> = emptyList(),
    val currentDocFile: String? = null,
    val currentDocTitle: String? = null,
    val docLoadToken: Pair<String, Int>? = null,
    val pendingDrawerOpen: Boolean = false,
    val pendingScrollToNodeId: Long? = null
)