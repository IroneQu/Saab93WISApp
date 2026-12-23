package pl.saab.wis

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.math.roundToInt

private val SaabBlue = Color(0xFF1E3A5F)
private val SaabGreen = Color(0xFF15803D)
private val SaabHighlight = Color(0xFFFDE68A)
private val SaabActiveBg = Color(0xFFDBEAFE)
private val CompactBarHeight = 42.dp

class MainActivity : ComponentActivity() {
    private val vm: WisViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        setContent {
            val baseDensity = LocalDensity.current
            val scaledDensity = remember(baseDensity, vm.ui.uiTextScalePercent) {
                Density(
                    density = baseDensity.density,
                    fontScale = baseDensity.fontScale * (vm.ui.uiTextScalePercent / 100f)
                )
            }
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                MaterialTheme(
                    colorScheme = lightColorScheme(primary = SaabBlue)
                ) {
                    WisApp(vm)
                }
            }
        }
    }
}

@Composable
private fun WisApp(vm: WisViewModel) {
    val ui = vm.ui
    when {
        ui.isInitializing -> LoadingScreen(
            displayName = ui.activeProfile.displayName,
            isPl = ui.language == "pl"
        )
        !ui.setup.isReady || ui.showSetupOverlay -> {
            SettingsAndSetupScreen(
                ui = ui,
                isInitialSetup = !ui.setup.isReady,
                onSelectProfile = { vm.switchProfile(it) },
                onPickDb = { vm.importFile(it, WisFileSlot.DB) },
                onPickZip = { vm.importFile(it, WisFileSlot.ZIP) },
                onPickFtDb = { vm.importFile(it, WisFileSlot.FT_DB) },
                onTextScaleChanged = { vm.updateTextScale(it) },
                onImageScaleChanged = { vm.updateImageScale(it) },
                onUiTextScaleChanged = { vm.updateUiTextScale(it) },
                onFitToScreenChanged = { vm.setFitToScreen(it) },
                onApplyPreset = { t, img, u, fit -> vm.applyDisplayPreset(t, img, u, fit) },
                onSetLanguage = { vm.setLanguage(it) },
                onDismiss = if (ui.setup.isReady) ({ vm.closeReimport() }) else null,
                onClearError = { vm.clearError() }
            )
        }
        else -> WisMainScreen(vm)
    }
}

@Composable
private fun LoadingScreen(displayName: String, isPl: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                displayName,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = SaabBlue
            )
            CircularProgressIndicator(
                color = SaabBlue,
                strokeWidth = 3.dp
            )
            Text(
                if (isPl) "Ładowanie danych..." else "Loading data...",
                color = Color(0xFF64748B),
                fontSize = 14.sp
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingsAndSetupScreen(
    ui: WisUiState,
    isInitialSetup: Boolean,
    onSelectProfile: (SaabProfile) -> Unit,
    onPickDb: (android.net.Uri) -> Unit,
    onPickZip: (android.net.Uri) -> Unit,
    onPickFtDb: (android.net.Uri) -> Unit,
    onTextScaleChanged: (Int) -> Unit,
    onImageScaleChanged: (Int) -> Unit,
    onUiTextScaleChanged: (Int) -> Unit,
    onFitToScreenChanged: (Boolean) -> Unit,
    onApplyPreset: (Int, Int, Int, Boolean) -> Unit,
    onSetLanguage: (String) -> Unit,
    onDismiss: (() -> Unit)?,
    onClearError: () -> Unit
) {
    val isPl = ui.language == "pl"
    val p = ui.activeProfile

    BackHandler(enabled = onDismiss != null && !ui.isImporting) {
        onDismiss?.invoke()
    }

    val dbLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickDb(uri)
    }
    val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickZip(uri)
    }
    val ftLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickFtDb(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                expandedHeight = 46.dp,
                title = {
                    Text(
                        when {
                            isInitialSetup && isPl -> "${p.displayName} — Konfiguracja"
                            isInitialSetup -> "${p.displayName} — Setup"
                            isPl -> "Ustawienia aplikacji"
                            else -> "App Settings"
                        },
                        color = Color.White,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SaabBlue),
                actions = {
                    if (onDismiss != null && !ui.isImporting) {
                        TextButton(onClick = onDismiss) {
                            Text(if (isPl) "Wróć" else "Back", color = Color.White)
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
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        if (isPl) "Model / profil WIS" else "WIS model / profile",
                        fontWeight = FontWeight.SemiBold,
                        color = SaabBlue
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SaabProfile.entries.forEach { profile ->
                            val ready = ui.profileStatuses[profile]?.isReady == true
                            val marker = if (ready) " ✓" else ""
                            FilterChip(
                                selected = profile == ui.activeProfile,
                                enabled = !ui.isImporting,
                                onClick = { onSelectProfile(profile) },
                                label = { Text("${profile.shortLabel}$marker") }
                            )
                        }
                    }
                }
            }

            if (!isInitialSetup) {
                DisplaySettingsCard(
                    ui = ui,
                    isPl = isPl,
                    onTextScaleChanged = onTextScaleChanged,
                    onImageScaleChanged = onImageScaleChanged,
                    onUiTextScaleChanged = onUiTextScaleChanged,
                    onFitToScreenChanged = onFitToScreenChanged,
                    onApplyPreset = onApplyPreset
                )

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            if (isPl) "Język interfejsu i dokumentów" else "Interface & document language",
                            fontWeight = FontWeight.SemiBold,
                            color = SaabBlue
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            FilterChip(
                                selected = isPl,
                                onClick = { onSetLanguage("pl") },
                                label = { Text("Polski (PL)") }
                            )
                            FilterChip(
                                selected = !isPl,
                                onClick = { onSetLanguage("en") },
                                label = { Text("English (EN)") }
                            )
                        }
                    }
                }

                Text(
                    if (isPl) "Pliki danych offline" else "Offline data files",
                    fontWeight = FontWeight.SemiBold,
                    color = SaabBlue,
                    modifier = Modifier.padding(top = 6.dp, start = 4.dp)
                )
            } else {
                Text(
                    if (isPl) {
                        "Wgraj pliki z folderu android_pack (np. skopiowane do Pobrane). " +
                            "Aplikacja skopiuje je raz do pamięci wewnętrznej — po imporcie kopie z Pobranych możesz usunąć."
                    } else {
                        "Select files from android_pack (e.g., copied to Downloads). " +
                            "The app copies them once to internal storage — you can delete the copies afterwards."
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            SetupCard(
                title = if (isPl) "1. Baza indeksów i wyszukiwarki (${p.dbName})" else "1. Index & search database (${p.dbName})",
                statusText = if (ui.setup.hasDb) {
                    "OK (${ui.setup.dbSizeMb} MB)"
                } else {
                    if (isPl) "Brak pliku" else "Missing file"
                },
                isDone = ui.setup.hasDb,
                buttonLabel = if (ui.setup.hasDb) {
                    if (isPl) "Podmień ${p.dbName}" else "Replace ${p.dbName}"
                } else {
                    if (isPl) "Wybierz ${p.dbName}" else "Select ${p.dbName}"
                },
                enabled = !ui.isImporting,
                onClick = { dbLauncher.launch(arrayOf("*/*")) }
            )

            SetupCard(
                title = if (isPl) "2. Archiwum procedur i rysunków (${p.zipName})" else "2. Procedures & images archive (${p.zipName})",
                statusText = if (ui.setup.hasZip) {
                    "OK (${ui.setup.zipSizeMb} MB)"
                } else {
                    if (isPl) "Brak pliku" else "Missing file"
                },
                isDone = ui.setup.hasZip,
                buttonLabel = if (ui.setup.hasZip) {
                    if (isPl) "Podmień ${p.zipName}" else "Replace ${p.zipName}"
                } else {
                    if (isPl) "Wybierz ${p.zipName}" else "Select ${p.zipName}"
                },
                enabled = !ui.isImporting,
                onClick = { zipLauncher.launch(arrayOf("*/*")) }
            )

            SetupCard(
                title = if (isPl) {
                    "3. FaultTrace — diagnostyka DTC (${p.ftDbName}, opcjonalnie)"
                } else {
                    "3. FaultTrace — DTC diagnostics (${p.ftDbName}, optional)"
                },
                statusText = if (ui.setup.hasFtDb) {
                    "OK (${ui.setup.ftDbSizeMb} MB)"
                } else {
                    if (isPl) "Nie wgrano (opcjonalne)" else "Not loaded (optional)"
                },
                isDone = ui.setup.hasFtDb,
                buttonLabel = if (ui.setup.hasFtDb) {
                    if (isPl) "Podmień ${p.ftDbName}" else "Replace ${p.ftDbName}"
                } else {
                    if (isPl) "Wybierz ${p.ftDbName}" else "Select ${p.ftDbName}"
                },
                enabled = !ui.isImporting,
                onClick = { ftLauncher.launch(arrayOf("*/*")) }
            )

            if (ui.isImporting) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(ui.importLabel, style = MaterialTheme.typography.bodySmall)
                    val progress = ui.importProgress
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress },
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

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun DisplaySettingsCard(
    ui: WisUiState,
    isPl: Boolean,
    onTextScaleChanged: (Int) -> Unit,
    onImageScaleChanged: (Int) -> Unit,
    onUiTextScaleChanged: (Int) -> Unit,
    onFitToScreenChanged: (Boolean) -> Unit,
    onApplyPreset: (Int, Int, Int, Boolean) -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (isPl) "Wyświetlanie i czytelność" else "Display & readability",
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                color = SaabBlue
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        if (isPl) "Dopasuj dokumenty do ekranu" else "Fit documents to screen width",
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp
                    )
                    Text(
                        if (isPl) {
                            "Zapobiega pomniejszaniu tekstu do widoku komputerowego."
                        } else {
                            "Prevents shrinking text down to desktop layout width."
                        },
                        color = Color(0xFF64748B),
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = ui.fitToScreen,
                    onCheckedChange = onFitToScreenChanged
                )
            }

            HorizontalDivider(color = Color(0xFFE2E8F0))

            // Skala tekstu dokumentów & FaultTrace
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        if (isPl) "Skala tekstu (dokumenty i FaultTrace)" else "Text size (docs & FaultTrace)",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "${ui.textScalePercent}%",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = SaabBlue
                    )
                }
                Slider(
                    value = ui.textScalePercent.toFloat(),
                    onValueChange = { raw ->
                        val snapped = ((raw / 10f).roundToInt() * 10).coerceIn(70, 200)
                        onTextScaleChanged(snapped)
                    },
                    valueRange = 70f..200f,
                    steps = 12
                )
            }

            // Rozmiar zdjęć i schematów
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        if (isPl) "Rozmiar zdjęć i schematów" else "Images & diagrams max size",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "${ui.imageScalePercent}%",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = SaabBlue
                    )
                }
                Slider(
                    value = ui.imageScalePercent.toFloat(),
                    onValueChange = { raw ->
                        val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(25, 100)
                        onImageScaleChanged(snapped)
                    },
                    valueRange = 25f..100f,
                    steps = 14
                )
            }

            // Skala tekstu interfejsu (menu / przyciski / listy)
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        if (isPl) "Skala tekstu w interfejsie" else "App UI text scale",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "${ui.uiTextScalePercent}%",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = SaabBlue
                    )
                }
                Slider(
                    value = ui.uiTextScalePercent.toFloat(),
                    onValueChange = { raw ->
                        val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(85, 130)
                        onUiTextScaleChanged(snapped)
                    },
                    valueRange = 85f..130f,
                    steps = 8
                )
            }

            // Podgląd proporcji tekstu i rysunku
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFF8FAFC), RoundedCornerShape(8.dp))
                    .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(8.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    if (isPl) {
                        "Podgląd: moment dokręcania 110 Nm"
                    } else {
                        "Preview: tightening torque 110 Nm"
                    },
                    fontSize = (13f * (ui.textScalePercent / 100f)).coerceIn(9f, 24f).sp,
                    color = Color(0xFF1E293B),
                    modifier = Modifier.fillMaxWidth()
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(ui.imageScalePercent / 100f)
                        .height(34.dp)
                        .background(Color(0xFFDBEAFE), RoundedCornerShape(4.dp))
                        .border(1.dp, SaabBlue.copy(alpha = 0.4f), RoundedCornerShape(4.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (isPl) "Rysunek (${ui.imageScalePercent}%)" else "Image (${ui.imageScalePercent}%)",
                        fontSize = 11.sp,
                        color = SaabBlue
                    )
                }
            }

            Text(
                if (isPl) {
                    "W dokumentach i FaultTrace możesz nadal powiększać rysunki palcami (pinch-to-zoom)."
                } else {
                    "You can still pinch-to-zoom images and diagrams inside documents and FaultTrace."
                },
                fontSize = 12.sp,
                color = Color(0xFF64748B)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onApplyPreset(100, 70, 100, true) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text(
                        if (isPl) "Zalecane" else "Recommended",
                        maxLines = 1,
                        fontSize = 12.sp
                    )
                }
                OutlinedButton(
                    onClick = { onApplyPreset(100, 100, 100, true) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text(
                        if (isPl) "Reset (100%)" else "Reset (100%)",
                        maxLines = 1,
                        fontSize = 12.sp
                    )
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
                color = if (isDone) SaabGreen else Color(0xFF64748B),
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
    val isPl = ui.language == "pl"
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val drawerSearchFocusRequester = remember { FocusRequester() }
    var drawerSearchArmed by remember { mutableStateOf(false) }
    var yearMenuOpen by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var lastLoadedSeq by remember(webViewRef) { mutableIntStateOf(-1) }
    var lastFitToScreen by remember(webViewRef) { mutableStateOf<Boolean?>(null) }

    val assetLoader = remember {
        WebViewAssetLoader.Builder()
            .addPathHandler("/wis/", WisZipPathHandler { vm.zipFile() })
            .addPathHandler("/ft/", FaultTraceAssetHandler { vm.ftDatabase() })
            .build()
    }

    LaunchedEffect(ui.pendingDrawerOpen) {
        if (ui.pendingDrawerOpen) {
            drawerState.open()
            vm.consumeDrawerOpen()
        }
    }

    LaunchedEffect(drawerState.targetValue, ui.drawerTab, ui.showFaultTrace) {
        drawerSearchArmed = false
        focusManager.clearFocus(force = true)
        webViewRef?.clearFocus()
        keyboardController?.hide()
    }

    LaunchedEffect(drawerSearchArmed) {
        if (drawerSearchArmed && drawerState.targetValue == DrawerValue.Open && ui.drawerTab == 0) {
            withFrameNanos { }
            runCatching { drawerSearchFocusRequester.requestFocus() }
            keyboardController?.show()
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

    LaunchedEffect(webViewRef, ui.language) {
        applyLangToWebView(webViewRef, ui.language)
    }

    val topSafePadding = WindowInsets.safeDrawing
        .only(WindowInsetsSides.Top)
        .asPaddingValues()
        .calculateTopPadding()
    val bottomSafePadding = WindowInsets.navigationBars
        .asPaddingValues()
        .calculateBottomPadding()
    val barTotalHeight = topSafePadding + CompactBarHeight
    val barTotalHeightDp = barTotalHeight.value.roundToInt()
    val useGlassOverlay = ui.fitToScreen && ui.docLoadToken != null && !ui.showFaultTrace

    var isTopBarVisible by remember { mutableStateOf(true) }

    LaunchedEffect(ui.docLoadToken, ui.showFaultTrace) {
        isTopBarVisible = true
    }

    val topBarOffsetPx by animateFloatAsState(
        targetValue = if (isTopBarVisible || ui.docLoadToken == null || ui.showFaultTrace) {
            0f
        } else {
            -with(LocalDensity.current) { barTotalHeight.toPx() }
        },
        animationSpec = tween(durationMillis = 180),
        label = "topBarOffset"
    )

    LaunchedEffect(
        webViewRef,
        ui.textScalePercent,
        ui.imageScalePercent,
        ui.fitToScreen,
        barTotalHeightDp,
        useGlassOverlay
    ) {
        val wv = webViewRef ?: return@LaunchedEffect
        val prevFit = lastFitToScreen
        lastFitToScreen = ui.fitToScreen
        if (prevFit != null && prevFit != ui.fitToScreen && ui.docLoadToken != null) {
            wv.settings.loadWithOverviewMode = !ui.fitToScreen
            wv.reload()
        } else {
            applyDisplaySettingsToWebView(
                webView = wv,
                textScalePercent = ui.textScalePercent,
                imageScalePercent = ui.imageScalePercent,
                fitToScreen = ui.fitToScreen,
                topOverlayHeightDp = if (ui.fitToScreen) barTotalHeightDp else 0,
                enableBackdropBlur = useGlassOverlay
            )
        }
    }

    BackHandler(enabled = drawerState.isOpen || ui.showFaultTrace || canGoBack) {
        when {
            drawerState.isOpen -> scope.launch { drawerState.close() }
            ui.showFaultTrace && ui.ftCurrentNode != null -> vm.ftGoBack()
            ui.showFaultTrace -> vm.closeFaultTrace()
            else -> webViewRef?.goBack()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier
                    .widthIn(max = 360.dp)
                    .fillMaxWidth(0.92f)
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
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
                                Text(
                                    if (isPl) "Rocznik ${ui.selectedYear} ▾" else "Model year ${ui.selectedYear} ▾",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            DropdownMenu(
                                expanded = yearMenuOpen,
                                onDismissRequest = { yearMenuOpen = false }
                            ) {
                                ui.years.forEach { yr ->
                                    DropdownMenuItem(
                                        text = { Text(if (isPl) "Rocznik $yr" else "Model year $yr") },
                                        onClick = {
                                            yearMenuOpen = false
                                            vm.selectYear(yr)
                                        }
                                    )
                                }
                            }
                        }
                        val hasExpanded = ui.expandedIds.isNotEmpty()
                        TextButton(
                            onClick = {
                                if (hasExpanded) vm.collapseAll() else vm.expandTopLevel()
                            },
                            enabled = ui.visibleRows.isNotEmpty()
                        ) {
                            Text(
                                when {
                                    hasExpanded && isPl -> "Zwiń"
                                    hasExpanded -> "Collapse"
                                    isPl -> "Rozwiń"
                                    else -> "Expand"
                                }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = ui.drawerTab == 0,
                            onClick = { vm.setDrawerTab(0) },
                            label = { Text(if (isPl) "Spis" else "Contents") }
                        )
                        FilterChip(
                            selected = ui.drawerTab == 1,
                            onClick = { vm.setDrawerTab(1) },
                            label = {
                                Text(
                                    if (isPl) "Ulubione (${ui.bookmarks.size})"
                                    else "Bookmarks (${ui.bookmarks.size})"
                                )
                            }
                        )
                    }

                    if (ui.drawerTab == 0) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            OutlinedTextField(
                                value = ui.searchQuery,
                                onValueChange = { vm.onSearchChanged(it) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusProperties { canFocus = drawerSearchArmed }
                                    .focusRequester(drawerSearchFocusRequester),
                                readOnly = !drawerSearchArmed,
                                singleLine = true,
                                placeholder = {
                                    Text(
                                        if (isPl) "Szukaj: P0300, B207, 110 Nm..."
                                        else "Search: P0300, B207, 110 Nm..."
                                    )
                                },
                                trailingIcon = {
                                    if (ui.searchQuery.isNotEmpty()) {
                                        TextButton(onClick = { vm.onSearchChanged("") }) {
                                            Text("×", fontSize = 18.sp)
                                        }
                                    }
                                }
                            )
                            if (!drawerSearchArmed) {
                                Box(
                                    modifier = Modifier
                                        .matchParentSize()
                                        .padding(end = if (ui.searchQuery.isNotEmpty()) 64.dp else 0.dp)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            drawerSearchArmed = true
                                        }
                                )
                            }
                        }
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
                                label = {
                                    Text(
                                        if (isPl) "Szukaj też w treści HTML"
                                        else "Search inside HTML body"
                                    )
                                }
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
                                        if (isPl) {
                                            "Brak ulubionych. Otwórz procedurę i kliknij ☆ w górnym pasku."
                                        } else {
                                            "No bookmarks yet. Open a procedure and tap ☆ in the top bar."
                                        },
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
                                                    vm.openDoc(b.docFile, b.title, b.year, b.titlePl)
                                                    scope.launch { drawerState.close() }
                                                }
                                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                        ) {
                                            Text(
                                                b.displayTitle(ui.language),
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
                            val searchListState = rememberLazyListState()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    if (isPl) {
                                        "Wyniki: ${ui.searchResults.size}" +
                                            if (ui.searchResults.size >= 150) " (pierwsze 150)" else ""
                                    } else {
                                        "Results: ${ui.searchResults.size}" +
                                            if (ui.searchResults.size >= 150) " (first 150)" else ""
                                    },
                                    fontSize = 12.sp,
                                    color = Color(0xFF64748B)
                                )
                                if (ui.searchFtResults.isNotEmpty()) {
                                    Text(
                                        text = "DTC: ${ui.searchFtResults.size}" +
                                            (if (ui.searchFtResults.size >= 50) "+" else "") + " ↓",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SaabBlue,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .clickable {
                                                scope.launch {
                                                    searchListState.animateScrollToItem(ui.searchResults.size)
                                                }
                                            }
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            LazyColumn(state = searchListState, modifier = Modifier.fillMaxSize()) {
                                items(ui.searchResults, key = { it.docFile }) { hit ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                vm.openDoc(hit.docFile, hit.title, titlePl = hit.titlePl)
                                                scope.launch { drawerState.close() }
                                            }
                                            .padding(horizontal = 14.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            hit.displayTitle(ui.language),
                                            color = Color(0xFF1D4ED8),
                                            fontSize = 14.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            hit.displayCrumb(ui.language),
                                            color = Color(0xFF64748B),
                                            fontSize = 11.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    HorizontalDivider(color = Color(0xFFEDF2F7))
                                }
                                if (ui.searchFtResults.isNotEmpty()) {
                                    item(key = "ft_section_header") {
                                        HorizontalDivider(color = Color(0xFFCBD5E1))
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(Color(0xFFF1F5F9))
                                                .padding(horizontal = 14.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = if (isPl) {
                                                    "FaultTrace (DTC): ${ui.searchFtResults.size}" +
                                                        if (ui.searchFtResults.size >= 50) " (pierwsze 50)" else ""
                                                } else {
                                                    "FaultTrace (DTC): ${ui.searchFtResults.size}" +
                                                        if (ui.searchFtResults.size >= 50) " (first 50)" else ""
                                                },
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = SaabBlue
                                            )
                                        }
                                        HorizontalDivider(color = Color(0xFFE2E8F0))
                                    }
                                    itemsIndexed(
                                        items = ui.searchFtResults,
                                        key = { idx, hit -> "ft_${hit.modelYear}_${hit.ecmName}_${hit.entryId}_$idx" }
                                    ) { _, hit ->
                                        val isOk = hit.resolveStatus == "ok"
                                        val missingSuffix = if (!isOk) {
                                            if (isPl) " [brak procedury]" else " [no procedure]"
                                        } else {
                                            ""
                                        }
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable(enabled = isOk) {
                                                    vm.startFtEntry(hit.entryId, openScreen = true)
                                                    scope.launch { drawerState.close() }
                                                }
                                                .padding(horizontal = 14.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = "${hit.dtcRaw} · ${hit.ecmName} (MY ${hit.modelYear})$missingSuffix",
                                                color = if (isOk) Color(0xFF1D4ED8) else Color(0xFF94A3B8),
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 14.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (hit.symptom.isNotBlank()) {
                                                Text(
                                                    text = hit.symptom,
                                                    color = Color(0xFF475569),
                                                    fontSize = 11.sp,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        HorizontalDivider(color = Color(0xFFEDF2F7))
                                    }
                                }
                            }
                        }

                        else -> {
                            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                                items(
                                    items = ui.visibleRows,
                                    key = { it.node.id },
                                    contentType = { it.node.kind }
                                ) { row ->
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
                                        val missingLbl = if (isPl) " [brak pliku]" else " [missing file]"
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(bg)
                                                .clickable(enabled = hasFile) {
                                                    vm.openDoc(n.docFile!!, n.title, titlePl = n.titlePl)
                                                    scope.launch { drawerState.close() }
                                                }
                                                .padding(start = padStart, end = 12.dp, top = 7.dp, bottom = 7.dp)
                                        ) {
                                            Text(
                                                text = n.displayTitle(ui.language) + if (!hasFile) missingLbl else "",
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
                                                text = "$arrow${n.displayTitle(ui.language)}",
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
        ) {
            val webViewTopPad = if (ui.fitToScreen) 0.dp else barTotalHeight

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(top = webViewTopPad, bottom = bottomSafePadding)
            ) {
                key(ui.activeProfile) {
                    WisWebView(
                        assetLoader = assetLoader,
                        currentLanguage = ui.language,
                        textScalePercent = ui.textScalePercent,
                        imageScalePercent = ui.imageScalePercent,
                        fitToScreen = ui.fitToScreen,
                        topOverlayHeightDp = if (ui.fitToScreen) barTotalHeightDp else 0,
                        enableBackdropBlur = useGlassOverlay,
                        onWebViewReady = { webViewRef = it },
                        onCanGoBackChanged = { canGoBack = it },
                        onPageTitleChanged = { url, title -> vm.updateTitleFromWebView(url, title) },
                        onCategoryLink = { code -> vm.openCategoryFromLink(code) },
                        onUnsupportedMedia = { name ->
                            Toast.makeText(
                                context,
                                if (isPl) "Format nieobsługiwany w WebView: $name" else "Unsupported format in WebView: $name",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onExternalBlocked = {
                            Toast.makeText(
                                context,
                                if (isPl) "Link zewnętrzny (aplikacja działa offline)" else "External link (offline mode)",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onScrollDirectionChanged = { showBar ->
                            isTopBarVisible = showBar
                        }
                    )
                }
            }

            if (ui.docLoadToken == null && !ui.showFaultTrace) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .padding(top = barTotalHeight, bottom = bottomSafePadding)
                        .padding(horizontal = 32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        ui.activeProfile.displayName,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = SaabBlue
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (isPl) "Rocznik: MY ${ui.selectedYear} · tryb offline"
                        else "Model year: ${ui.selectedYear} · offline mode",
                        color = Color(0xFF64748B)
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = { scope.launch { drawerState.open() } }) {
                        Text(if (isPl) "Otwórz spis treści / szukaj" else "Open contents / search")
                    }
                    if (ui.setup.hasFtDb) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = { vm.openFaultTrace() }) {
                            Text(if (isPl) "Uruchom FaultTrace (DTC)" else "Open FaultTrace (DTC)")
                        }
                    }
                }
            }

            if (ui.showFaultTrace) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .padding(top = barTotalHeight, bottom = bottomSafePadding)
                ) {
                    FaultTraceScreen(
                        ui = ui,
                        assetLoader = assetLoader,
                        isDrawerOpen = drawerState.targetValue == DrawerValue.Open,
                        onQueryChanged = { vm.onFtSearchChanged(it) },
                        onToggleAllYears = { vm.toggleFtAllYears() },
                        onToggleEcm = { vm.toggleFtEcm(it) },
                        onExpandAllEcms = { vm.expandAllFtEcms() },
                        onCollapseAllEcms = { vm.collapseAllFtEcms() },
                        onSelectEntry = { vm.startFtEntry(it) },
                        onEdgeClick = { edge ->
                            when (edge.resolveStatus) {
                                "ok" -> vm.openFtStep(edge.toStep, edge.toNode)
                                "terminal" -> {
                                    Toast.makeText(
                                        context,
                                        if (isPl) "Zakończono procedurę FaultTrace" else "FaultTrace procedure completed",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    vm.ftResetToSearch()
                                }
                                else -> Toast.makeText(
                                    context,
                                    if (isPl) "Krok niedostępny w danych WIS" else "Step unavailable in WIS data",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onBack = { vm.ftGoBack() },
                        onReturnToSearch = { vm.ftResetToSearch() },
                        onClose = { vm.closeFaultTrace() }
                    )
                }
            }

            CompactWisTopBar(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .graphicsLayer { translationY = topBarOffsetPx },
                title = when {
                    ui.showFaultTrace -> "FaultTrace · MY ${ui.selectedYear}"
                    else -> ui.displayCurrentDocTitle() ?: "${ui.activeProfile.shortLabel} · MY ${ui.selectedYear}"
                },
                isPl = isPl,
                language = ui.language,
                activeProfile = ui.activeProfile,
                isProfileReady = { ui.profileStatuses[it]?.isReady == true },
                showFaultTrace = ui.showFaultTrace,
                hasFtDb = ui.setup.hasFtDb,
                canGoBack = !ui.showFaultTrace && canGoBack,
                showBookmark = !ui.showFaultTrace && ui.currentDocFile != null,
                isBookmarked = vm.isCurrentBookmarked(),
                useGlassOverlay = useGlassOverlay,
                hasOpenDoc = ui.docLoadToken != null && !ui.showFaultTrace,
                onOpenDrawer = { scope.launch { drawerState.open() } },
                onBack = { webViewRef?.goBack() },
                onToggleLanguage = { vm.toggleLanguage() },
                onSelectProfile = { vm.switchProfile(it) },
                onToggleFaultTrace = {
                    if (ui.showFaultTrace) vm.closeFaultTrace() else vm.openFaultTrace()
                },
                onToggleBookmark = { vm.toggleBookmark() },
                onOpenSettings = { vm.openReimport() }
            )
        }
    }
}

@Composable
private fun CompactWisTopBar(
    modifier: Modifier = Modifier,
    title: String,
    isPl: Boolean,
    language: String,
    activeProfile: SaabProfile,
    isProfileReady: (SaabProfile) -> Boolean,
    showFaultTrace: Boolean,
    hasFtDb: Boolean,
    canGoBack: Boolean,
    showBookmark: Boolean,
    isBookmarked: Boolean,
    useGlassOverlay: Boolean,
    hasOpenDoc: Boolean,
    onOpenDrawer: () -> Unit,
    onBack: () -> Unit,
    onToggleLanguage: () -> Unit,
    onSelectProfile: (SaabProfile) -> Unit,
    onToggleFaultTrace: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var profileMenuOpen by remember { mutableStateOf(false) }

    val barBrush = when {
        useGlassOverlay -> Brush.verticalGradient(
            listOf(
                SaabBlue.copy(alpha = 0.80f),
                SaabBlue.copy(alpha = 0.66f)
            )
        )
        hasOpenDoc -> Brush.verticalGradient(
            listOf(
                SaabBlue.copy(alpha = 0.92f),
                SaabBlue.copy(alpha = 0.84f)
            )
        )
        else -> Brush.verticalGradient(listOf(SaabBlue, SaabBlue))
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(barBrush)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .height(CompactBarHeight)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CompactBarAction(
                label = "☰",
                fontSize = 18.sp,
                fontWeight = FontWeight.Normal,
                horizontalPadding = 8.dp,
                onClick = onOpenDrawer
            )
            Text(
                text = title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
            )
            if (canGoBack) {
                CompactBarAction(
                    label = "‹",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Normal,
                    horizontalPadding = 5.dp,
                    onClick = onBack
                )
            }
            CompactBarAction(
                label = language.uppercase(Locale.ROOT),
                fontSize = 11.sp,
                horizontalPadding = 5.dp,
                onClick = onToggleLanguage
            )
            Box {
                CompactBarAction(
                    label = "${activeProfile.shortLabel} ▾",
                    color = Color(0xFFBFDBFE),
                    fontSize = 11.sp,
                    horizontalPadding = 4.dp,
                    onClick = { profileMenuOpen = true }
                )
                DropdownMenu(
                    expanded = profileMenuOpen,
                    onDismissRequest = { profileMenuOpen = false }
                ) {
                    SaabProfile.entries.forEach { profile ->
                        val ready = isProfileReady(profile)
                        val prefix = when {
                            profile == activeProfile -> "● "
                            ready -> "✓ "
                            else -> "○ "
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "$prefix${profile.shortLabel}" +
                                        if (!ready) (if (isPl) " (brak danych)" else " (no data)") else ""
                                )
                            },
                            onClick = {
                                profileMenuOpen = false
                                onSelectProfile(profile)
                            }
                        )
                    }
                }
            }
            CompactBarAction(
                label = if (showFaultTrace) "WIS" else "FT",
                color = if (hasFtDb || showFaultTrace) Color(0xFFFDE047) else Color(0xFF94A3B8),
                fontSize = 11.sp,
                horizontalPadding = 5.dp,
                onClick = onToggleFaultTrace
            )
            if (showBookmark) {
                CompactBarAction(
                    label = if (isBookmarked) "★" else "☆",
                    color = if (isBookmarked) Color(0xFFFDE047) else Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Normal,
                    horizontalPadding = 5.dp,
                    onClick = onToggleBookmark
                )
            }
            CompactBarAction(
                label = "⚙",
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                horizontalPadding = 6.dp,
                onClick = onOpenSettings
            )
        }
        if (useGlassOverlay) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = Color.White.copy(alpha = 0.18f)
            )
        }
    }
}

@Composable
private fun CompactBarAction(
    label: String,
    color: Color = Color.White,
    fontSize: androidx.compose.ui.unit.TextUnit = 12.sp,
    fontWeight: FontWeight = FontWeight.Bold,
    horizontalPadding: androidx.compose.ui.unit.Dp = 6.dp,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = color,
            fontWeight = fontWeight,
            fontSize = fontSize,
            maxLines = 1
        )
    }
}

private sealed class FtTreeRow(val key: String) {
    class EcmHeader(
        val group: FtEcmGroup,
        val isExpanded: Boolean
    ) : FtTreeRow("ecm_${group.ecmName}")

    class DtcLeaf(
        val hit: FtDtcHit,
        uniqueKey: String
    ) : FtTreeRow(uniqueKey)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun FaultTraceScreen(
    ui: WisUiState,
    assetLoader: WebViewAssetLoader,
    isDrawerOpen: Boolean = false,
    onQueryChanged: (String) -> Unit,
    onToggleAllYears: () -> Unit,
    onToggleEcm: (String) -> Unit,
    onExpandAllEcms: () -> Unit,
    onCollapseAllEcms: () -> Unit,
    onSelectEntry: (String) -> Unit,
    onEdgeClick: (FtEdge) -> Unit,
    onBack: () -> Unit,
    onReturnToSearch: () -> Unit,
    onClose: () -> Unit
) {
    val isPl = ui.language == "pl"
    val node = ui.ftCurrentNode
    val isSearchVisible = node == null
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val ftSearchFocusRequester = remember { FocusRequester() }
    var ftSearchArmed by remember { mutableStateOf(false) }

    LaunchedEffect(isSearchVisible, isDrawerOpen) {
        ftSearchArmed = false
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    LaunchedEffect(ftSearchArmed) {
        if (ftSearchArmed && isSearchVisible && !isDrawerOpen) {
            withFrameNanos { }
            runCatching { ftSearchFocusRequester.requestFocus() }
            keyboardController?.show()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
    ) {
        if (node == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    OutlinedTextField(
                        value = ui.ftQuery,
                        onValueChange = onQueryChanged,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusProperties { canFocus = ftSearchArmed && !isDrawerOpen }
                            .focusRequester(ftSearchFocusRequester),
                        readOnly = !ftSearchArmed || isDrawerOpen,
                        singleLine = true,
                        placeholder = {
                            Text(
                                if (isPl) "Kod DTC lub moduł: P0300, B1927, ACC..."
                                else "DTC code or module: P0300, B1927, ACC..."
                            )
                        },
                        trailingIcon = {
                            if (ui.ftQuery.isNotEmpty()) {
                                TextButton(onClick = { onQueryChanged("") }) {
                                    Text("×", fontSize = 18.sp)
                                }
                            }
                        }
                    )
                    if (!ftSearchArmed && !isDrawerOpen) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .padding(end = if (ui.ftQuery.isNotEmpty()) 64.dp else 0.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    ftSearchArmed = true
                                }
                        )
                    }
                }
                TextButton(onClick = onClose) {
                    Text(if (isPl) "Zamknij" else "Close")
                }
            }

            // Filtr rocznika + przycisk Zwiń / Rozwiń dla drzewa błędów
            val showingTree = ui.ftQuery.trim().length < 2
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !ui.ftAllYears,
                    onClick = { if (ui.ftAllYears) onToggleAllYears() },
                    label = { Text("MY ${ui.selectedYear}") }
                )
                FilterChip(
                    selected = ui.ftAllYears,
                    onClick = { if (!ui.ftAllYears) onToggleAllYears() },
                    label = { Text(if (isPl) "Wszystkie" else "All years") }
                )
                Spacer(Modifier.weight(1f))
                if (showingTree && ui.ftEcmGroups.isNotEmpty()) {
                    val anyExpanded = ui.ftExpandedEcms.isNotEmpty()
                    TextButton(
                        onClick = {
                            if (anyExpanded) onCollapseAllEcms() else onExpandAllEcms()
                        }
                    ) {
                        Text(
                            when {
                                anyExpanded && isPl -> "Zwiń"
                                anyExpanded -> "Collapse"
                                isPl -> "Rozwiń"
                                else -> "Expand"
                            }
                        )
                    }
                }
            }

            if (ui.ftError != null) {
                Text(
                    ui.ftError,
                    color = Color(0xFF991B1B),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                )
            }

            if (ui.ftIsSearching || ui.ftIsLoadingTree) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            HorizontalDivider(modifier = Modifier.padding(top = 4.dp))

            if (showingTree) {
                val treeRows = remember(ui.ftEcmGroups, ui.ftExpandedEcms, ui.ftDtcByEcm) {
                    buildList {
                        for (g in ui.ftEcmGroups) {
                            val isExp = ui.ftExpandedEcms.contains(g.ecmName)
                            add(FtTreeRow.EcmHeader(g, isExp))
                            if (isExp) {
                                val dtcs = ui.ftDtcByEcm[g.ecmName].orEmpty()
                                dtcs.forEachIndexed { idx, hit ->
                                    add(
                                        FtTreeRow.DtcLeaf(
                                            hit = hit,
                                            uniqueKey = "dtc_${g.ecmName}_${hit.modelYear}_${hit.entryId}_$idx"
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                if (ui.ftEcmGroups.isEmpty() && !ui.ftIsLoadingTree) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            if (isPl) {
                                if (ui.ftAllYears) "Brak kodów DTC w bazie ${ui.activeProfile.ftDbName}."
                                else "Brak kodów DTC dla rocznika MY ${ui.selectedYear}."
                            } else {
                                if (ui.ftAllYears) "No DTC codes in ${ui.activeProfile.ftDbName}."
                                else "No DTC codes for MY ${ui.selectedYear}."
                            },
                            color = Color(0xFF64748B)
                        )
                        if (!ui.ftAllYears) {
                            OutlinedButton(onClick = onToggleAllYears) {
                                Text(if (isPl) "Pokaż wszystkie roczniki" else "Show all model years")
                            }
                        }
                    }
                } else {
                    Text(
                        if (isPl) {
                            "Drzewo błędów · moduły: ${ui.ftEcmGroups.size}"
                        } else {
                            "Fault tree · modules: ${ui.ftEcmGroups.size}"
                        },
                        fontSize = 12.sp,
                        color = Color(0xFF64748B),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(treeRows, key = { it.key }) { row ->
                            when (row) {
                                is FtTreeRow.EcmHeader -> {
                                    val arrow = if (row.isExpanded) "▾ " else "▸ "
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(if (row.isExpanded) Color(0xFFF1F5F9) else Color.White)
                                            .clickable { onToggleEcm(row.group.ecmName) }
                                            .padding(horizontal = 14.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "$arrow${row.group.ecmName}",
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            color = SaabBlue,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "(${row.group.count})",
                                            fontSize = 12.sp,
                                            color = Color(0xFF64748B)
                                        )
                                    }
                                    HorizontalDivider(color = Color(0xFFE2E8F0))
                                }

                                is FtTreeRow.DtcLeaf -> {
                                    val hit = row.hit
                                    val isOk = hit.resolveStatus == "ok"
                                    val yrSuffix = if (ui.ftAllYears) " (MY ${hit.modelYear})" else ""
                                    val missingSuffix = if (!isOk) {
                                        if (isPl) " [brak procedury]" else " [no procedure]"
                                    } else {
                                        ""
                                    }
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = isOk) { onSelectEntry(hit.entryId) }
                                            .padding(start = 30.dp, end = 14.dp, top = 9.dp, bottom = 9.dp)
                                    ) {
                                        Text(
                                            text = "${hit.dtcRaw}$yrSuffix$missingSuffix",
                                            color = if (isOk) Color(0xFF1D4ED8) else Color(0xFF94A3B8),
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp
                                        )
                                        if (hit.symptom.isNotBlank()) {
                                            Text(
                                                text = hit.symptom,
                                                color = Color(0xFF475569),
                                                fontSize = 12.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = Color(0xFFEDF2F7))
                                }
                            }
                        }
                    }
                }
            } else {
                Text(
                    if (isPl) "Znaleziono: ${ui.ftResults.size}" else "Found: ${ui.ftResults.size}",
                    fontSize = 12.sp,
                    color = Color(0xFF64748B),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(
                        items = ui.ftResults,
                        key = { idx, hit -> "res_${hit.modelYear}_${hit.ecmName}_${hit.entryId}_$idx" }
                    ) { _, hit ->
                        val isOk = hit.resolveStatus == "ok"
                        val missingSuffix = if (!isOk) {
                            if (isPl) " [brak procedury]" else " [no procedure]"
                        } else {
                            ""
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = isOk) { onSelectEntry(hit.entryId) }
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                "${hit.dtcRaw} · ${hit.ecmName} (MY ${hit.modelYear})$missingSuffix",
                                color = if (isOk) Color(0xFF1D4ED8) else Color(0xFF94A3B8),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                            if (hit.symptom.isNotBlank()) {
                                Text(
                                    hit.symptom,
                                    color = Color(0xFF475569),
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        HorizontalDivider(color = Color(0xFFEDF2F7))
                    }
                }
            }
        } else {
            // Widok aktywnego kroku FaultTrace
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFF1F5F9))
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onBack) {
                    Text(if (isPl) "‹ Wstecz" else "‹ Back")
                }
                Text(
                    node.title.ifBlank {
                        if (isPl) "Krok ${node.nodeId}" else "Step ${node.nodeId}"
                    },
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (ui.ftBackStack.isNotEmpty()) {
                    TextButton(onClick = onReturnToSearch) {
                        Text(if (isPl) "Lista" else "List")
                    }
                }
                TextButton(onClick = onClose) {
                    Text(if (isPl) "Zamknij" else "Close")
                }
            }

            var ftWebView by remember { mutableStateOf<WebView?>(null) }
            DisposableEffect(Unit) {
                onDispose {
                    ftWebView?.stopLoading()
                    ftWebView?.destroy()
                    ftWebView = null
                }
            }

            val htmlContent = remember(
                node.stepZip,
                node.nodeId,
                node.bodyText,
                node.question,
                node.assets,
                ui.imageScalePercent
            ) {
                buildFtHtml(node, ui.imageScalePercent)
            }

            val nodeRenderKey = remember(node.stepZip, node.nodeId, htmlContent) {
                Triple(node.stepZip, node.nodeId, htmlContent)
            }

            val textScaleRef = rememberUpdatedState(ui.textScalePercent)

            AndroidView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(AndroidColor.WHITE)
                        settings.javaScriptEnabled = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.supportZoom()
                        settings.textZoom = textScaleRef.value.coerceIn(70, 220)
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: WebResourceRequest
                            ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)
                        }
                        ftWebView = this
                    }
                },
                update = { wv ->
                    wv.settings.textZoom = ui.textScalePercent.coerceIn(70, 220)
                    if (wv.tag != nodeRenderKey) {
                        wv.tag = nodeRenderKey
                        wv.scrollTo(0, 0)
                        wv.loadDataWithBaseURL(
                            "https://appassets.androidplatform.net/ft/",
                            htmlContent,
                            "text/html",
                            "utf-8",
                            null
                        )
                    }
                }
            )

            if (node.edges.isNotEmpty()) {
                HorizontalDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 150.dp)
                        .verticalScroll(rememberScrollState())
                        .background(Color(0xFFF8FAFC))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    node.edges.forEach { edge ->
                        when (edge.resolveStatus) {
                            "terminal" -> {
                                Button(
                                    onClick = { onEdgeClick(edge) },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(containerColor = SaabGreen),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                                ) {
                                    Text(
                                        edge.label,
                                        textAlign = TextAlign.Center,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            "ok" -> {
                                Button(
                                    onClick = { onEdgeClick(edge) },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(containerColor = SaabBlue),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                                ) {
                                    Text(
                                        edge.label,
                                        textAlign = TextAlign.Center,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            else -> {
                                OutlinedButton(
                                    onClick = { onEdgeClick(edge) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                                ) {
                                    Text(
                                        edge.label,
                                        color = Color(0xFF64748B),
                                        textAlign = TextAlign.Center,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth()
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

private fun escapeHtml(raw: String): String = raw
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
    .replace("\n", "<br>")

private fun buildFtHtml(node: FtNodeDetail, imageScalePercent: Int): String {
    val imgPct = imageScalePercent.coerceIn(25, 100)
    val bodyEsc = escapeHtml(node.bodyText)
    val qEsc = escapeHtml(node.question)
    val imgs = node.assets.joinToString("\n") { key ->
        val safeKey = escapeHtml(key)
        """<div class="ft-img"><img src="https://appassets.androidplatform.net/ft/$safeKey"/></div>"""
    }
    return """
        <!DOCTYPE html>
        <html>
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <style>
            body { font-family: sans-serif; font-size: 15px; line-height: 1.5; color: #1e293b; padding: 12px; margin: 0; }
            .q { margin-top: 16px; padding: 12px; background: #eff6ff; border-left: 4px solid #1e3a5f; font-weight: 600; }
            .ft-img { margin: 12px 0; text-align: center; }
            .ft-img img { width: ${imgPct}%; max-width: 100%; height: auto; display: inline-block; border: 1px solid #e2e8f0; border-radius: 6px; box-sizing: border-box; }
          </style>
        </head>
        <body>
          <div>$bodyEsc</div>
          $imgs${if (qEsc.isNotBlank()) "<div class=\"q\">$qEsc</div>" else ""}
        </body>
        </html>
    """.trimIndent()
}

private fun applyLangToWebView(webView: WebView?, lang: String) {
    val cls = if (lang == "pl") "lang-pl" else "lang-en"
    webView?.evaluateJavascript(
        "document.documentElement.classList.remove('lang-en','lang-pl');" +
            "document.documentElement.classList.add('$cls');",
        null
    )
}

private fun applyDisplaySettingsToWebView(
    webView: WebView?,
    textScalePercent: Int,
    imageScalePercent: Int,
    fitToScreen: Boolean,
    topOverlayHeightDp: Int = 0,
    enableBackdropBlur: Boolean = false
) {
    val wv = webView ?: return
    wv.settings.textZoom = textScalePercent.coerceIn(70, 220)
    val imgPct = imageScalePercent.coerceIn(25, 100)
    val padTop = topOverlayHeightDp.coerceAtLeast(0)
    val css = "img{max-width:${imgPct}% !important;height:auto !important;}" +
        if (padTop > 0) {
            "html{scroll-padding-top:${padTop + 6}px !important;}" +
                "body{padding-top:${padTop + 8}px !important;}"
        } else {
            ""
        }
    val viewportJs = if (fitToScreen) {
        "var vm=document.querySelector('meta[name=\"viewport\"]');" +
            "if(!vm){vm=document.createElement('meta');vm.name='viewport';vm.setAttribute('data-wis-injected','1');(document.head||document.documentElement).appendChild(vm);vm.content='width=device-width,initial-scale=1.0';}"
    } else {
        "var vm=document.querySelector('meta[data-wis-injected=\"1\"]');if(vm){vm.remove();}"
    }
    val blurJs = if (enableBackdropBlur && padTop > 0) {
        "var gb=document.getElementById('wis-glass-bar');" +
            "if(!gb){gb=document.createElement('div');gb.id='wis-glass-bar';" +
            "gb.style.cssText='position:fixed;top:0;left:0;right:0;pointer-events:none;z-index:2147483647;" +
            "-webkit-backdrop-filter:blur(8px);backdrop-filter:blur(8px);background:transparent;';" +
            "(document.body||document.documentElement).appendChild(gb);}" +
            "gb.style.height='${padTop}px';"
    } else {
        "var gb=document.getElementById('wis-glass-bar');if(gb){gb.remove();}"
    }
    val js = "(function(){$viewportJs" +
        "var id='wis-display-tuning';var s=document.getElementById(id);" +
        "if(!s){s=document.createElement('style');s.id=id;(document.head||document.documentElement).appendChild(s);}" +
        "s.textContent='$css';$blurJs})();"
    wv.evaluateJavascript(js, null)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WisWebView(
    assetLoader: WebViewAssetLoader,
    currentLanguage: String,
    textScalePercent: Int,
    imageScalePercent: Int,
    fitToScreen: Boolean,
    topOverlayHeightDp: Int = 0,
    enableBackdropBlur: Boolean = false,
    onWebViewReady: (WebView) -> Unit,
    onCanGoBackChanged: (Boolean) -> Unit,
    onPageTitleChanged: (String?, String?) -> Unit,
    onCategoryLink: (String) -> Unit,
    onUnsupportedMedia: (String) -> Unit,
    onExternalBlocked: () -> Unit,
    onScrollDirectionChanged: (Boolean) -> Unit = {}
) {
    var holder by remember { mutableStateOf<WebView?>(null) }
    val langRef = rememberUpdatedState(currentLanguage)
    val textScaleRef = rememberUpdatedState(textScalePercent)
    val imgScaleRef = rememberUpdatedState(imageScalePercent)
    val fitRef = rememberUpdatedState(fitToScreen)
    val topOverlayRef = rememberUpdatedState(topOverlayHeightDp)
    val blurRef = rememberUpdatedState(enableBackdropBlur)
    val scrollDirRef = rememberUpdatedState(onScrollDirectionChanged)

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
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.supportZoom()
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = !fitRef.value
                settings.textZoom = textScaleRef.value.coerceIn(70, 220)

                var lastScrollY = 0
                setOnScrollChangeListener { _, _, scrollY, _, _ ->
                    val delta = scrollY - lastScrollY
                    lastScrollY = scrollY
                    when {
                        scrollY <= 8 -> scrollDirRef.value(true)
                        delta < -12 -> scrollDirRef.value(true)
                        delta > 16 -> scrollDirRef.value(false)
                    }
                }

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
                        val path = uri.path.orEmpty().lowercase(Locale.ROOT)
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
                        applyLangToWebView(view, langRef.value)
                        applyDisplaySettingsToWebView(
                            webView = view,
                            textScalePercent = textScaleRef.value,
                            imageScalePercent = imgScaleRef.value,
                            fitToScreen = fitRef.value,
                            topOverlayHeightDp = topOverlayRef.value,
                            enableBackdropBlur = blurRef.value
                        )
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