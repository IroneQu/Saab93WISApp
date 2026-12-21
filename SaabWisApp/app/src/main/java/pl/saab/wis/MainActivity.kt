package pl.saab.wis

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream

private val SaabBlue = Color(0xFF1E3A5F)
private val SaabHighlight = Color(0xFFFDE68A)
private val SaabActiveBg = Color(0xFFDBEAFE)

class MainActivity : ComponentActivity() {
    private val vm: WisViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(primary = SaabBlue)
            ) {
                WisApp(vm)
            }
        }
    }
}

@Composable
private fun WisApp(vm: WisViewModel) {
    val ui = vm.ui
    if (!ui.setup.isReady || ui.showSetupOverlay) {
        SetupScreen(
            ui = ui,
            onPickDb = { vm.importFile(it, WisStorage.DB_NAME) },
            onPickZip = { vm.importFile(it, WisStorage.ZIP_NAME) },
            onDismiss = if (ui.setup.isReady) ({ vm.closeReimport() }) else null,
            onClearError = { vm.clearError() }
        )
    } else {
        WisMainScreen(vm)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupScreen(
    ui: WisUiState,
    onPickDb: (android.net.Uri) -> Unit,
    onPickZip: (android.net.Uri) -> Unit,
    onDismiss: (() -> Unit)?,
    onClearError: () -> Unit
) {
    val dbLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickDb(uri)
    }
    val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickZip(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Saab 9-3 WIS — Konfiguracja", color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SaabBlue),
                actions = {
                    if (onDismiss != null && !ui.isImporting) {
                        TextButton(onClick = onDismiss) {
                            Text("Wróć", color = Color.White)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                "Wgraj dwa pliki z folderu android_pack (np. skopiowane do Pobrane). " +
                    "Aplikacja skopiuje je raz do pamięci wewnętrznej — po imporcie kopie z Pobranych możesz usunąć.",
                style = MaterialTheme.typography.bodyMedium
            )

            SetupCard(
                title = "1. Baza indeksów i wyszukiwarki (wis.db)",
                statusText = if (ui.setup.hasDb) "OK (${ui.setup.dbSizeMb} MB)" else "Brak pliku",
                isDone = ui.setup.hasDb,
                buttonLabel = if (ui.setup.hasDb) "Podmień wis.db" else "Wybierz wis.db",
                enabled = !ui.isImporting,
                onClick = { dbLauncher.launch(arrayOf("*/*")) }
            )

            SetupCard(
                title = "2. Archiwum procedur i rysunków (wis_assets.zip)",
                statusText = if (ui.setup.hasZip) "OK (${ui.setup.zipSizeMb} MB)" else "Brak pliku",
                isDone = ui.setup.hasZip,
                buttonLabel = if (ui.setup.hasZip) "Podmień wis_assets.zip" else "Wybierz wis_assets.zip",
                enabled = !ui.isImporting,
                onClick = { zipLauncher.launch(arrayOf("*/*")) }
            )

            if (ui.isImporting) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(ui.importLabel, style = MaterialTheme.typography.bodySmall)
                    val p = ui.importProgress
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            if (ui.importError != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFEE2E2)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            ui.importError,
                            color = Color(0xFF991B1B),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(onClick = onClearError) { Text("OK") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupCard(
    title: String,
    statusText: String,
    isDone: Boolean,
    buttonLabel: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(
                statusText,
                color = if (isDone) Color(0xFF15803D) else Color(0xFF64748B),
                style = MaterialTheme.typography.bodySmall
            )
            Button(onClick = onClick, enabled = enabled) {
                Text(buttonLabel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WisMainScreen(vm: WisViewModel) {
    val ui = vm.ui
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val listState = rememberLazyListState()
    var yearMenuOpen by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var lastLoadedSeq by remember(webViewRef) { mutableIntStateOf(-1) }

    val assetLoader = remember {
        WebViewAssetLoader.Builder()
            .addPathHandler("/wis/", WisZipPathHandler { vm.zipFile() })
            .build()
    }

    LaunchedEffect(ui.pendingDrawerOpen) {
        if (ui.pendingDrawerOpen) {
            drawerState.open()
            vm.consumeDrawerOpen()
        }
    }

    LaunchedEffect(ui.pendingScrollToNodeId, ui.visibleRows) {
        val targetId = ui.pendingScrollToNodeId ?: return@LaunchedEffect
        val idx = ui.visibleRows.indexOfFirst { it.node.id == targetId }
        if (idx >= 0) {
            listState.animateScrollToItem(idx)
            vm.consumeScrollTarget()
        }
    }

    val docLoad = ui.docLoadToken
    LaunchedEffect(webViewRef, docLoad) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (docLoad != null && docLoad.second != lastLoadedSeq) {
            lastLoadedSeq = docLoad.second
            wv.loadUrl(docLoad.first)
        }
    }

    BackHandler(enabled = drawerState.isOpen || canGoBack) {
        if (drawerState.isOpen) {
            scope.launch { drawerState.close() }
        } else {
            webViewRef?.goBack()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        // Gesty tylko przy otwartej szufladzie — nie przeszkadzają w przesuwaniu schematów SVG
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier
                    .widthIn(max = 360.dp)
                    .fillMaxWidth(0.92f)
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Wybór rocznika + Zwiń
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            OutlinedButton(
                                onClick = { yearMenuOpen = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Rocznik ${ui.selectedYear} ▾")
                            }
                            DropdownMenu(
                                expanded = yearMenuOpen,
                                onDismissRequest = { yearMenuOpen = false }
                            ) {
                                ui.years.forEach { yr ->
                                    DropdownMenuItem(
                                        text = { Text("Model year $yr") },
                                        onClick = {
                                            yearMenuOpen = false
                                            vm.selectYear(yr)
                                        }
                                    )
                                }
                            }
                        }
                        TextButton(onClick = { vm.collapseAll() }) {
                            Text("Zwiń")
                        }
                    }

                    // Zakładki Drzewo / Ulubione + przełącznik FTS4
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = ui.drawerTab == 0,
                            onClick = { vm.setDrawerTab(0) },
                            label = { Text("Spis") }
                        )
                        FilterChip(
                            selected = ui.drawerTab == 1,
                            onClick = { vm.setDrawerTab(1) },
                            label = { Text("Ulubione (${ui.bookmarks.size})") }
                        )
                    }

                    if (ui.drawerTab == 0) {
                        OutlinedTextField(
                            value = ui.searchQuery,
                            onValueChange = { vm.onSearchChanged(it) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            singleLine = true,
                            placeholder = { Text("Szukaj: P0300, B207, 110 Nm...") },
                            trailingIcon = {
                                if (ui.searchQuery.isNotEmpty()) {
                                    TextButton(onClick = { vm.onSearchChanged("") }) {
                                        Text("×", fontSize = 18.sp)
                                    }
                                }
                            }
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            FilterChip(
                                selected = ui.searchFullText,
                                onClick = { vm.toggleFullText() },
                                label = { Text("Szukaj też w treści HTML") }
                            )
                            if (ui.isSearching) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(top = 6.dp))

                    // Zawartość listy
                    when {
                        ui.drawerTab == 1 -> {
                            if (ui.bookmarks.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(24.dp),
                                    contentAlignment = Alignment.TopCenter
                                ) {
                                    Text(
                                        "Brak ulubionych. Otwórz procedurę i kliknij ☆ w górnym pasku.",
                                        color = Color(0xFF64748B)
                                    )
                                }
                            } else {
                                LazyColumn(modifier = Modifier.fillMaxSize()) {
                                    items(ui.bookmarks, key = { "${it.year}_${it.docFile}" }) { b ->
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    vm.openDoc(b.docFile, b.title, b.year)
                                                    scope.launch { drawerState.close() }
                                                }
                                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                        ) {
                                            Text(
                                                b.title,
                                                color = Color(0xFF1D4ED8),
                                                fontSize = 14.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                "MY ${b.year} · ${b.docFile}",
                                                color = Color(0xFF64748B),
                                                fontSize = 11.sp
                                            )
                                        }
                                        HorizontalDivider(color = Color(0xFFEDF2F7))
                                    }
                                }
                            }
                        }

                        ui.searchQuery.trim().length >= 2 -> {
                            Text(
                                "Wyniki: ${ui.searchResults.size}" +
                                    if (ui.searchResults.size >= 150) " (pierwsze 150)" else "",
                                fontSize = 12.sp,
                                color = Color(0xFF64748B),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(ui.searchResults, key = { it.docFile }) { hit ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                vm.openDoc(hit.docFile, hit.title)
                                                scope.launch { drawerState.close() }
                                            }
                                            .padding(horizontal = 14.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            hit.title,
                                            color = Color(0xFF1D4ED8),
                                            fontSize = 14.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            hit.crumb,
                                            color = Color(0xFF64748B),
                                            fontSize = 11.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    HorizontalDivider(color = Color(0xFFEDF2F7))
                                }
                            }
                        }

                        else -> {
                            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                                items(ui.visibleRows, key = { it.node.id }) { row ->
                                    val n = row.node
                                    val isHighlight = ui.highlightNodeId == n.id
                                    val isActiveDoc = n.kind == "doc" && n.docFile != null &&
                                        n.docFile == ui.currentDocFile
                                    val bg = when {
                                        isHighlight -> SaabHighlight
                                        isActiveDoc -> SaabActiveBg
                                        else -> Color.Transparent
                                    }
                                    val padStart = (10 + row.depth * 14).dp
                                    if (n.kind == "doc") {
                                        val hasFile = n.docFile != null
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(bg)
                                                .clickable(enabled = hasFile) {
                                                    vm.openDoc(n.docFile!!, n.title)
                                                    scope.launch { drawerState.close() }
                                                }
                                                .padding(start = padStart, end = 12.dp, top = 7.dp, bottom = 7.dp)
                                        ) {
                                            Text(
                                                text = n.title + if (!hasFile) " [brak pliku]" else "",
                                                fontSize = 13.sp,
                                                color = if (hasFile) Color(0xFF1D4ED8) else Color(0xFF94A3B8),
                                                fontWeight = if (isActiveDoc) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    } else {
                                        val arrow = if (row.isExpanded) "▾ " else "▸ "
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(bg)
                                                .clickable { vm.toggleNode(n) }
                                                .padding(start = padStart, end = 12.dp, top = 8.dp, bottom = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "$arrow${n.title}",
                                                fontSize = if (n.kind == "section") 14.sp else 13.sp,
                                                fontWeight = if (n.kind == "section") FontWeight.Bold else FontWeight.Medium,
                                                color = if (n.kind == "section") SaabBlue else Color(0xFF334155),
                                                modifier = Modifier.weight(1f),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "(${n.docCount})",
                                                fontSize = 11.sp,
                                                color = Color(0xFF64748B)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = SaabBlue),
                    navigationIcon = {
                        TextButton(onClick = { scope.launch { drawerState.open() } }) {
                            Text("☰", color = Color.White, fontSize = 20.sp)
                        }
                    },
                    title = {
                        Text(
                            text = ui.currentDocTitle ?: "Saab 9-3 WIS · MY ${ui.selectedYear}",
                            color = Color.White,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        if (canGoBack) {
                            TextButton(onClick = { webViewRef?.goBack() }) {
                                Text("‹", color = Color.White, fontSize = 24.sp)
                            }
                        }
                        if (ui.currentDocFile != null) {
                            TextButton(onClick = { vm.toggleBookmark() }) {
                                Text(
                                    if (vm.isCurrentBookmarked()) "★" else "☆",
                                    color = if (vm.isCurrentBookmarked()) Color(0xFFFDE047) else Color.White,
                                    fontSize = 20.sp
                                )
                            }
                        }
                        TextButton(onClick = { vm.openReimport() }) {
                            Text("⚙", color = Color.White, fontSize = 18.sp)
                        }
                    }
                )
            }
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                WisWebView(
                    assetLoader = assetLoader,
                    onWebViewReady = { webViewRef = it },
                    onCanGoBackChanged = { canGoBack = it },
                    onPageTitleChanged = { url, title -> vm.updateTitleFromWebView(url, title) },
                    onCategoryLink = { code -> vm.openCategoryFromLink(code) },
                    onUnsupportedMedia = { name ->
                        Toast.makeText(
                            context,
                            "Format nieobsługiwany w WebView: $name",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onExternalBlocked = {
                        Toast.makeText(
                            context,
                            "Link zewnętrzny (aplikacja działa offline)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )

                if (ui.docLoadToken == null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.White)
                            .padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "Saab 9-3 (9440) WIS",
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            color = SaabBlue
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Rocznik: MY ${ui.selectedYear} · tryb offline",
                            color = Color(0xFF64748B)
                        )
                        Spacer(Modifier.height(20.dp))
                        Button(onClick = { scope.launch { drawerState.open() } }) {
                            Text("Otwórz spis treści / szukaj")
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WisWebView(
    assetLoader: WebViewAssetLoader,
    onWebViewReady: (WebView) -> Unit,
    onCanGoBackChanged: (Boolean) -> Unit,
    onPageTitleChanged: (String?, String?) -> Unit,
    onCategoryLink: (String) -> Unit,
    onUnsupportedMedia: (String) -> Unit,
    onExternalBlocked: () -> Unit
) {
    var holder by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            holder?.stopLoading()
            holder?.destroy()
            holder = null
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(AndroidColor.WHITE)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.supportZoom()
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest
                    ): WebResourceResponse? {
                        if (request.url.path == "/favicon.ico") {
                            return WebResourceResponse(
                                "image/x-icon",
                                null,
                                204,
                                "No Content",
                                emptyMap(),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                        return assetLoader.shouldInterceptRequest(request.url)
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest
                    ): Boolean {
                        val uri = request.url
                        val host = uri.host.orEmpty()
                        if (host != "appassets.androidplatform.net") {
                            onExternalBlocked()
                            return true
                        }
                        val path = uri.path.orEmpty().lowercase()
                        val frag = uri.fragment.orEmpty()
                        if (path == "/wis/index.html" && frag.contains("cat/")) {
                            val catCode = frag.substringAfter("cat/").substringBefore("/")
                            if (catCode.isNotBlank()) onCategoryLink(catCode)
                            return true
                        }
                        if (path.endsWith(".eps") || path.endsWith(".swf")) {
                            onUnsupportedMedia(uri.lastPathSegment ?: path)
                            return true
                        }
                        return false
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        onCanGoBackChanged(view.canGoBack())
                        onPageTitleChanged(url, view.title)
                    }

                    override fun doUpdateVisitedHistory(
                        view: WebView,
                        url: String?,
                        isReload: Boolean
                    ) {
                        onCanGoBackChanged(view.canGoBack())
                    }
                }

                holder = this
                onWebViewReady(this)
            }
        }
    )
}