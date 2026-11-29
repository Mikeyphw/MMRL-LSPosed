package io.github.mikeyphw.mmrl.lsposed

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private fun openGitHub(context: Context, link: String) {
    val uri = Uri.parse(link)
    require(uri.scheme == "https" && uri.host == "github.com" &&
        uri.port == -1 && uri.userInfo == null)
    context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
internal fun DiscoverPage(padding: PaddingValues) {
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    var term by rememberSaveable { mutableStateOf("") }
    var ordering by rememberSaveable { mutableStateOf(VectorModuleCatalog.Sort.UPDATED_NEWEST) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<VectorModuleCatalog.Result?>(null) }
    var message by remember { mutableStateOf("") }
    var visibleLimit by rememberSaveable { mutableIntStateOf(EcosystemPresentation.DISCOVER_PAGE) }

    LaunchedEffect(term, ordering) { visibleLimit = EcosystemPresentation.DISCOVER_PAGE }

    fun load() {
        if (busy) return
        busy = true
        message = ""
        coroutine.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { VectorModuleCatalog.load(context.applicationContext) }
            }
            result.onSuccess { catalog = it }.onFailure {
                message = "LSPosed catalog unavailable. Check your connection or Private DNS and retry."
            }
            busy = false
        }
    }
    LaunchedEffect(Unit) {
        // Render previously verified local metadata without waiting for DNS timeout.
        val savedCatalog = withContext(Dispatchers.IO) {
            VectorModuleCatalog.cached(context.applicationContext)
        }
        if (savedCatalog != null) catalog = savedCatalog
        load()
    }
    val results = remember(catalog, term, ordering) {
        VectorModuleCatalog.sort(
            VectorModuleCatalog.filter(catalog?.modules.orEmpty(), term), ordering)
    }
    val visibleResults = results.take(visibleLimit)
    LazyColumn(Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Discover modules", style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold)
            Text("Official LSPosed module repository used by Vector. " +
                "Catalog entries are community-published; review publisher and compatibility before installing.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            OutlinedTextField(value = term, onValueChange = { term = it.take(80) },
                label = { Text("Search LSPosed modules") },
                singleLine = true, modifier = Modifier.fillMaxWidth().testTag("discover_query"))
            if (term.isNotEmpty()) TextButton(onClick = { term = "" },
                modifier = Modifier.testTag("discover_clear_query")) { Text("Clear search") }
        }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { load() }, enabled = !busy,
                    modifier = Modifier.testTag("discover_search")) {
                    Text(if (busy) "Loading…" else "Refresh catalog")
                }
                Box {
                    OutlinedButton(onClick = { sortMenuOpen = true },
                        modifier = Modifier.testTag("discover_sort")) {
                        Text("Sort: " + when (ordering) {
                            VectorModuleCatalog.Sort.UPDATED_NEWEST -> "Newest"
                            VectorModuleCatalog.Sort.UPDATED_OLDEST -> "Oldest"
                            VectorModuleCatalog.Sort.MOST_STARS -> "Most stars"
                            VectorModuleCatalog.Sort.FEWEST_STARS -> "Fewest stars"
                            VectorModuleCatalog.Sort.NAME_AZ -> "Name A–Z"
                            VectorModuleCatalog.Sort.NAME_ZA -> "Name Z–A"
                        })
                    }
                    DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                        VectorModuleCatalog.Sort.entries.forEach { sort ->
                            DropdownMenuItem(text = { Text(when (sort) {
                                VectorModuleCatalog.Sort.UPDATED_NEWEST -> "Recently updated"
                                VectorModuleCatalog.Sort.UPDATED_OLDEST -> "Oldest updates"
                                VectorModuleCatalog.Sort.MOST_STARS -> "Most stars"
                                VectorModuleCatalog.Sort.FEWEST_STARS -> "Fewest stars"
                                VectorModuleCatalog.Sort.NAME_AZ -> "Name A–Z"
                                VectorModuleCatalog.Sort.NAME_ZA -> "Name Z–A"
                            }) }, onClick = { ordering = sort; sortMenuOpen = false },
                                modifier = Modifier.testTag("discover_sort_${sort.name.lowercase()}"))
                        }
                    }
                }
            }
            if (catalog != null) Text("${results.size} matches · ${catalog!!.modules.size} catalog entries · local sorting",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp))
        }
        val active = catalog
        if (active != null && active.cached) item {
            Text(active.warning, color = MaterialTheme.colorScheme.tertiary)
        }
        if (message.isNotBlank()) item { Text(message, color = MaterialTheme.colorScheme.error) }
        if (busy && active == null) item { Text("Loading LSPosed catalog…") }
        if (!busy && active != null && results.isEmpty()) item {
            Text(if (term.isBlank()) "The saved catalog contains no displayable modules."
                else "No modules match your search. Try a package name or clear the search.")
            if (term.isNotBlank()) TextButton(onClick = { term = "" },
                modifier = Modifier.testTag("discover_empty_reset")) { Text("Show all modules") }
        }
        items(visibleResults, key = { it.packageName }) { repo ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(repo.title, style = MaterialTheme.typography.titleMedium)
                    Text(repo.packageName, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (repo.summary.isNotBlank()) Text(repo.summary,
                        style = MaterialTheme.typography.bodySmall, maxLines = 3,
                        overflow = TextOverflow.Ellipsis)
                    Text(buildString {
                        append("${repo.stars} stars")
                        if (repo.version.isNotBlank()) append(" · ${repo.version}")
                        if (repo.updated.length >= 10) append(" · ${repo.updated.take(10)}")
                    }, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall)
                    OutlinedButton(onClick = {
                        val uri = Uri.parse(repo.pageUrl)
                        if (uri.scheme == "https" && uri.host == "modules.lsposed.org" &&
                            uri.userInfo == null && uri.port == -1) {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, uri)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }.onFailure { message = "No browser available to open module details" }
                        }
                    }) { Text("View module details") }
                }
            }
        }
        if (visibleResults.size < results.size) item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Showing ${visibleResults.size} of ${results.size} matching modules",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    visibleLimit = EcosystemPresentation.nextLimit(visibleLimit, results.size)
                }, modifier = Modifier.testTag("discover_show_more")) { Text("Show more modules") }
            }
        }
    }
}

@Composable
internal fun DownloadsPage(padding: PaddingValues) {
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(0) }
    var releaseQuery by rememberSaveable { mutableStateOf("") }
    var runQuery by rememberSaveable { mutableStateOf("") }
    var artifactQuery by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var releases by androidx.compose.runtime.remember { mutableStateOf<List<GitHubEcosystem.Release>?>(null) }
    var runs by androidx.compose.runtime.remember { mutableStateOf<List<GitHubEcosystem.Run>?>(null) }
    var selectedRun by remember { mutableStateOf<GitHubEcosystem.Run?>(null) }
    var artifacts by remember { mutableStateOf<List<GitHubEcosystem.Artifact>?>(null) }
    var message by rememberSaveable { mutableStateOf("") }
    var saved by androidx.compose.runtime.remember { mutableStateOf<VerifiedDownload.Saved?>(null) }
    var history by remember { mutableStateOf<List<VerifiedDownload.Saved>?>(null) }
    var ciHistory by remember { mutableStateOf<List<CiArtifactDownload.Saved>?>(null) }
    var ciSelected by remember { mutableStateOf<CiArtifactDownload.Saved?>(null) }
    var currentAttemptOnly by rememberSaveable { mutableStateOf(true) }
    var queueEntries by remember { mutableStateOf<List<QueueEntry>>(emptyList()) }
    var queueError by remember { mutableStateOf(false) }
    var apkJournal by remember { mutableStateOf(ApkJournalSnapshot(emptyList(), emptyList())) }
    var batchSelection by remember { mutableStateOf(emptyList<QueuedSource>()) }
    var review by remember { mutableStateOf<ApkReview?>(null) }
    var reviewItem by remember { mutableStateOf("") }
    var reviewBusy by remember { mutableStateOf(false) }
    var apkError by remember { mutableStateOf(false) }
    fun stageReview(item: String = "", action: () -> ApkReview) {
        if (reviewBusy || review != null) return
        reviewBusy = true; message = ""
        coroutine.launch {
            var prepared: ApkReview? = null
            try {
                val result = withContext(Dispatchers.IO) { runCatching { action().also { prepared = it } } }
                result.onSuccess { reviewItem = item; review = it; prepared = null }
                    .onFailure { message = "APK review refused; check package, signing identity, SDK and archive integrity" }
            } finally {
                prepared?.close()
                if (item.isNotEmpty() && review == null) runCatching { ApkInstallHandoff.get(context).reviewCancelled(item) }
                reviewBusy = false
            }
        }
    }
    val importApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) stageReview { ApkInstallHandoff.stage(context.applicationContext,
            requireNotNull(context.contentResolver.openInputStream(uri)), null) }
    }
    fun batchAction(onSuccess: () -> Unit = {}, action: () -> Unit) {
        if (reviewBusy) return
        reviewBusy = true
        coroutine.launch {
            try { withContext(Dispatchers.IO) { runCatching { action(); ApkBatchActions.snapshot(context.applicationContext) } }
                .onSuccess { apkJournal = it; onSuccess() }.onFailure { message = "Batch action refused; inspect item and Activity state" }
            } finally { reviewBusy = false }
        }
    }
    DisposableEffect(review) {
        val owned = review; val item = reviewItem
        onDispose {
            owned?.close()
            if (owned != null && item.isNotEmpty()) runCatching { ApkInstallHandoff.get(context).reviewCancelled(item) }
        }
    }
    review?.let { current ->
        ApkReviewDialog(current, reviewBusy, onDismiss = { review = null }, onApprove = { codes ->
            if (!reviewBusy) {
                reviewBusy = true
                val item = reviewItem
                coroutine.launch {
                    try {
                        withContext(Dispatchers.IO) { runCatching {
                            ApkInstallHandoff.submit(context.applicationContext, current, current.approve(codes), item)
                        } }.onSuccess { message = "Session submitted. Use the Android confirmation action when it appears." }
                            .onFailure { message = "Installer handoff refused or uncertain; inspect Activity before any new review" }
                    } finally { review = null; reviewBusy = false }
                }
            }
        })
    }

    // The application owns transfers; recomposition, tab switching and navigation do not cancel them.
    // This effect reads local snapshots only and stops polling when the screen leaves composition.
    LaunchedEffect(Unit) {
        while (isActive) {
            withContext(Dispatchers.IO) { runCatching { AppTransferQueue.get(context.applicationContext).snapshot() } }
                .onSuccess { queueEntries = it; queueError = false }
                .onFailure { queueError = true }
            withContext(Dispatchers.IO) { runCatching { ApkBatchActions.snapshot(context.applicationContext) } }
                .onSuccess { apkJournal = it; apkError = false }.onFailure { apkError = true }
            delay(500)
        }
    }
    fun queueAction(action: (DurableTransferQueue) -> Unit) {
        coroutine.launch {
            withContext(Dispatchers.IO) { runCatching {
                val queue = AppTransferQueue.get(context.applicationContext)
                action(queue); queue.snapshot()
            } }.onSuccess { queueEntries = it; queueError = false }
                .onFailure { message = "Download queue action refused; inspect queue and storage" }
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("downloads_list"),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Verified downloads", style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold)
            Text("First-party releases and GitHub Actions artifacts. " +
                "CI ZIP downloads require a GitHub token with Actions: read permission. " +
                "SHA-256 is not APK signer trust or release qualification.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = tab == 0, onClick = {
                    if (tab != 0) { tab = 0; selectedRun = null; artifacts = null; message = "" }
                }, label = { Text("Releases") })
                FilterChip(selected = tab == 1, onClick = {
                    if (tab != 1) { tab = 1; selectedRun = null; artifacts = null; message = "" }
                }, label = { Text("CI artifacts") })
            }
        }
        item {
            val currentQuery = if (tab == 0) releaseQuery else runQuery
            OutlinedTextField(value = currentQuery, onValueChange = {
                if (tab == 0) releaseQuery = it.take(80) else runQuery = it.take(80)
            }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("downloads_query"),
                label = { Text(if (tab == 0) "Filter releases and asset names" else "Filter runs by ID, status or commit") })
            if (currentQuery.isNotEmpty()) TextButton(onClick = {
                if (tab == 0) releaseQuery = "" else runQuery = ""
            }, modifier = Modifier.testTag("downloads_clear_query")) { Text("Clear filter") }
        }
        item {
            Button(onClick = {
                val requestedTab = tab // Immutable request ownership across asynchronous tab changes.
                busy = true; message = ""; saved = null
                if (requestedTab == 1) { selectedRun = null; artifacts = null }
                coroutine.launch {
                    if (requestedTab == 0) {
                        val result = withContext(Dispatchers.IO) { runCatching { GitHubEcosystem.releases(context.applicationContext) } }
                        result.onSuccess { releases = it }.onFailure {
                            if (tab == requestedTab) message = it.message?.take(180) ?: "GitHub unavailable"
                        }
                    } else {
                        val result = withContext(Dispatchers.IO) { runCatching { GitHubEcosystem.recentRuns(context.applicationContext) } }
                        result.onSuccess { runs = it }.onFailure {
                            if (tab == requestedTab) message = it.message?.take(180) ?: "GitHub unavailable"
                        }
                    }
                    busy = false
                }
            }, enabled = !busy, modifier = Modifier.testTag("downloads_load")) {
                Text(if (busy) "Loading…" else "Load from GitHub")
            }
        }
        if (message.isNotBlank()) item { Text(message, color = MaterialTheme.colorScheme.error) }
        if (apkError) item { Text("APK journal unavailable; no installation result assumed", color = MaterialTheme.colorScheme.error) }
        item {
            OutlinedButton(onClick = { importApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) },
                enabled = !reviewBusy && review == null && !apkError, modifier = Modifier.testTag("apk_import_review")) { Text("Review APK from device") }
            Text("Imported APKs have no verified publisher or published digest. CI evidence is never an installation input.", style = MaterialTheme.typography.bodySmall)
        }
        if (batchSelection.isNotEmpty()) item {
            Text("${batchSelection.size} APKs selected · ${batchSelection.sumOf { it.size } / 1024} KiB")
            OutlinedButton(onClick = {
                val sources = batchSelection.toList()
                batchAction(onSuccess = { batchSelection = emptyList() }) {
                    val batch = ApkBatchActions.plan(context.applicationContext, sources)
                    // Each transfer can fail independently; planned items remain durable for manual retry.
                    ApkInstallHandoff.get(context.applicationContext).snapshot().items.filter { it.batch == batch }.forEach { row ->
                        runCatching { ApkBatchActions.queue(context.applicationContext, row.id) }
                    }
                }
            }, enabled = !reviewBusy && !apkError) { Text("Create batch and queue downloads") }
            TextButton(onClick = { batchSelection = emptyList() }, enabled = !reviewBusy) { Text("Clear selection") }
        }
        if (apkJournal.items.isNotEmpty()) item { Text("APK batches", style = MaterialTheme.typography.titleMedium) }
        items(apkJournal.items, key = { "apk-batch-${it.id}" }) { row ->
            ApkBatchRow(row, reviewBusy || apkError || review != null,
                onQueue = { batchAction { ApkBatchActions.queue(context.applicationContext, row.id) } },
                onReview = { stageReview(row.id) { ApkBatchActions.review(context.applicationContext, row.id) } },
                onCancel = { batchAction { ApkBatchActions.cancel(context.applicationContext, row.id) } })
        }
        if (apkJournal.receipts.isNotEmpty()) item { Text("Android installation receipts", style = MaterialTheme.typography.titleMedium) }
        items(apkJournal.receipts, key = { "apk-install-${it.id}" }) { receipt ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${receipt.packageName} · ${receipt.state.name}")
                Text("Install operation ${receipt.id}", style = MaterialTheme.typography.labelSmall)
                if (receipt.state == ApkInstallState.CONFIRMATION_REQUIRED && ApkInstallHandoff.pending(receipt.id)) {
                    OutlinedButton(onClick = {
                        val action = ApkInstallHandoff.takeConfirmation(receipt.id)
                        if (action != null) runCatching { context.startActivity(action) }.onFailure {
                            message = "Android confirmation could not open; installation outcome is uncertain"
                            batchAction { ApkInstallHandoff.get(context.applicationContext).update(receipt.id, ApkInstallState.UNKNOWN) }
                        }
                    }, enabled = !reviewBusy, modifier = Modifier.testTag("apk_android_confirm")) { Text("Open Android installation confirmation") }
                }
                if (receipt.unresolved && receipt.sessionId >= 0) {
                    OutlinedButton(onClick = { batchAction { ApkInstallHandoff.cancelPending(context.applicationContext, receipt.id) } }, enabled = !reviewBusy && review == null) {
                        Text("Cancel exact pending Android session")
                    }
                }
                if (receipt.state == ApkInstallState.UNKNOWN) {
                    Text("Check Android installed apps before acknowledging. This does not establish success or retry installation.")
                    OutlinedButton(onClick = { batchAction { ApkInstallHandoff.reconcile(context.applicationContext, receipt.id) } }, enabled = !reviewBusy) {
                        Text("Acknowledge unknown outcome (no retry)")
                    }
                }
            }
        }
        if (queueError) item { Text("Download queue unavailable. No transfer was assumed successful.", color = MaterialTheme.colorScheme.error) }
        item {
            Text("Download queue", style = MaterialTheme.typography.titleMedium)
            Text("At most two active transfers. Interrupted transfers require explicit retry. Verified files never install automatically.",
                style = MaterialTheme.typography.bodySmall)
        }
        items(queueEntries, key = { "queue-${it.id}" }) { row ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(row.source.name, style = MaterialTheme.typography.titleSmall)
                    Text("${row.state.name} · ${(row.bytes * 100L / row.source.size).toInt()}% · attempt ${row.attempt}/3")
                    row.failure?.let { Text(it.name, style = MaterialTheme.typography.bodySmall) }
                    if (row.activityId.isNotEmpty()) Text("Activity: ${row.activityId}", style = MaterialTheme.typography.labelSmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (row.state in setOf(QueueStatus.QUEUED, QueueStatus.RUNNING, QueueStatus.RETRY_WAIT, QueueStatus.INTERRUPTED)) {
                            OutlinedButton(onClick = { queueAction { it.cancel(row.id) } }, modifier = Modifier.testTag("downloads_cancel")) { Text("Cancel download") }
                        }
                        if (row.state in setOf(QueueStatus.FAILED, QueueStatus.CANCELLED, QueueStatus.INTERRUPTED)) {
                            OutlinedButton(onClick = { queueAction { it.retry(row.id) } }, modifier = Modifier.testTag("downloads_retry")) { Text("Retry") }
                        }
                        if (row.state == QueueStatus.SUCCEEDED) {
                            OutlinedButton(onClick = {
                                coroutine.launch {
                                    if (row.source.kind == "RELEASE") {
                                        val found = withContext(Dispatchers.IO) { runCatching { AppTransferQueue.findRelease(context.applicationContext, row) }.getOrNull() }
                                        if (found == null) message = "Verified file or receipt unavailable" else saved = found
                                    } else {
                                        val found = withContext(Dispatchers.IO) { runCatching { AppTransferQueue.findCi(context.applicationContext, row) }.getOrNull() }
                                        if (found == null) message = "Verified CI archive or receipt unavailable" else { tab = 1; ciSelected = found }
                                    }
                                }
                            }) { Text("Select verified file") }
                        }
                        if (!row.active) OutlinedButton(onClick = { queueAction { it.remove(row.id) } }) { Text("Remove queue entry") }
                    }
                }
            }
        }

        item {
            OutlinedButton(onClick = {
                busy = true; message = ""
                coroutine.launch {
                    withContext(Dispatchers.IO) { runCatching {
                        VerifiedDownload.listSaved(context.applicationContext)
                    } }.onSuccess { history = it }.onFailure {
                        message = it.message?.take(180) ?: "Cannot read saved files"
                    }
                    busy = false
                }
            }, enabled = !busy, modifier = Modifier.testTag("downloads_saved")) {
                Text("My verified files")
            }
        }
        if (history != null) {
            if (history!!.isEmpty()) item { Text("No previously verified downloads") }
            items(history!!, key = { it.file.name }) { entry ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(entry.file.name, style = MaterialTheme.typography.titleSmall)
                        Text("SHA-256 ${entry.sha256.take(18)}…", style = MaterialTheme.typography.bodySmall)
                        Text(entry.releaseTag?.let { "GitHub release $it · source metadata bound" }
                            ?: "Legacy hash-only receipt · source not recorded",
                            style = MaterialTheme.typography.labelSmall)
                        OutlinedButton(onClick = { saved = entry }) { Text("Select verified file") }
                    }
                }
            }
        }
        if (saved != null) item {
            Text("SHA-256 checked file in private storage: ${saved!!.file.name}")
            Text("APK package and signing certificate are NOT qualified. " +
                "Check publisher and installer identity before accepting installation.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                val selected = saved ?: return@OutlinedButton
                if (busy) return@OutlinedButton
                busy = true
                coroutine.launch {
                    val stillValid = withContext(Dispatchers.IO) { runCatching {
                        VerifiedDownload.recheckSaved(context.applicationContext, selected)
                    }.getOrDefault(false) }
                    if (!stillValid) {
                        saved = null
                        message = "Saved file or receipt changed. Reload My verified files."
                    } else {
                        runCatching {
                            val file = selected.file
                            if (file.name.endsWith(".apk", true)) {
                                stageReview { ApkInstallHandoff.reviewSaved(context.applicationContext, selected) }
                            } else {
                                require(file.name.endsWith(".zip", true))
                                val uri = FileProvider.getUriForFile(context,
                                    "${context.packageName}.verified-files", file)
                                context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, "application/zip")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }
                        }.onFailure { message = "No compatible file viewer installed" }
                    }
                    busy = false
                }
            }, enabled = !busy && !reviewBusy && !apkError) { Text(if (saved!!.file.name.endsWith(".apk", true)) "Review SHA-256 checked APK" else "Open SHA-256 checked file") }
        }
        if (tab == 1) item {
            OutlinedButton(onClick = {
                busy = true; message = ""
                coroutine.launch {
                    withContext(Dispatchers.IO) { runCatching {
                        CiArtifactDownload.listSaved(context.applicationContext)
                    } }.onSuccess { ciHistory = it }.onFailure {
                        message = "Could not verify saved CI archives"
                    }
                    busy = false
                }
            }, enabled = !busy, modifier = Modifier.testTag("ci_archive_history")) {
                Text("My verified CI archives")
            }
        }
        if (tab == 1 && ciHistory != null) {
            if (ciHistory!!.isEmpty()) item { Text("No saved CI archives") }
            items(ciHistory!!, key = { it.file.name }) { entry ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Run ${entry.runId} attempt ${entry.attempt} · artifact ${entry.artifactId}")
                        Text("${entry.entryCount} ZIP entries · SHA-256 ${entry.sha256.take(16)}…")
                        Text("GitHub archive hash verified; APK publisher and signer NOT qualified")
                        OutlinedButton(onClick = { ciSelected = entry },
                            modifier = Modifier.testTag("ci_archive_select")) {
                            Text("Inspect saved archive")
                        }
                    }
                }
            }
        }
        if (tab == 1 && ciSelected != null) item {
            val entry = ciSelected!!
            Text("Saved CI archive · ${entry.entryCount} entries · no APK installation")
            OutlinedButton(onClick = {
                busy = true; message = ""
                coroutine.launch {
                    withContext(Dispatchers.IO) { runCatching {
                        CiArtifactDownload.extractEvidence(context.applicationContext, entry)
                    } }.onSuccess { count ->
                        message = "Extracted $count bounded text evidence files to private storage; no APK extracted"
                    }.onFailure {
                        message = it.message?.take(180) ?: "Archive changed or no text evidence"
                    }
                    busy = false
                }
            }, enabled = !busy, modifier = Modifier.testTag("ci_archive_extract_evidence")) {
                Text("Verify and extract text evidence")
            }
        }
        if (tab == 0) {
            val entries = releases
            val filtered = entries.orEmpty().filter { release ->
                EcosystemPresentation.matches(releaseQuery, release.name, release.tag,
                    release.assets.joinToString(" ") { it.name })
            }
            if (entries == null && !busy) item { Text("Load the official releases when you're ready.") }
            if (entries != null && entries.isEmpty()) item { Text("No public non-prerelease GitHub releases found") }
            if (entries != null && entries.isNotEmpty()) item {
                Text("${filtered.size} of ${entries.size} releases",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (entries != null && entries.isNotEmpty() && filtered.isEmpty()) item {
                Text("No releases match this filter. Try the tag or asset filename.")
                TextButton(onClick = { releaseQuery = "" },
                    modifier = Modifier.testTag("downloads_empty_reset")) { Text("Show all releases") }
            }
            items(filtered, key = { it.tag }) { release ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(release.name.ifBlank { release.tag }, style = MaterialTheme.typography.titleMedium)
                        Text("${release.assets.size} release assets · Check publisher and signer before installation",
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { runCatching { openGitHub(context, release.htmlUrl) }
                            .onFailure { message = "No browser available" } }) {
                            Text("View release")
                        }
                        release.assets.forEach { asset ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${asset.name} · ${asset.size / 1024} KiB", style = MaterialTheme.typography.bodyMedium)
                                Text(if (asset.verifiedDownloadable)
                                    "GitHub-published SHA-256: ${asset.digest?.removePrefix("sha256:")?.take(16)}… · signer not checked"
                                    else "No verifiable SHA-256 or unsupported file; browser only",
                                    style = MaterialTheme.typography.labelSmall)
                                if (asset.verifiedDownloadable) {
                                    OutlinedButton(onClick = {
                                        queueAction { it.enqueue(AppTransferQueue.release(asset)) }
                                    }, enabled = !queueError, modifier = Modifier.testTag("verified_download")) {
                                        Text("Queue SHA-256 verified download")
                                    }
                                    if (asset.name.endsWith(".apk", true)) {
                                        val source = AppTransferQueue.release(asset)
                                        FilterChip(selected = source in batchSelection, onClick = {
                                            batchSelection = if (source in batchSelection) batchSelection - source
                                                else (batchSelection + source).take(32)
                                        }, enabled = !reviewBusy, label = { Text("Select for APK batch") })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val entries = runs
            val filtered = entries.orEmpty().filter { run ->
                EcosystemPresentation.matches(runQuery, run.id.toString(), run.commit,
                    run.status, run.headBranch, run.event)
            }
            if (entries == null && !busy) item {
                Text("Load recent GitHub Actions runs. Artifacts open on GitHub and may require sign-in.")
            }
            if (entries != null && entries.isEmpty()) item { Text("No public CI runs found") }
            if (entries != null && entries.isNotEmpty()) item {
                Text("${filtered.size} of ${entries.size} recent CI runs",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (entries != null && entries.isNotEmpty() && filtered.isEmpty()) item {
                Text("No runs match this filter.")
                TextButton(onClick = { runQuery = "" },
                    modifier = Modifier.testTag("downloads_empty_reset")) { Text("Show all runs") }
            }
            val active = selectedRun
            if (active != null) {
                item {
                    Text("Selected run ${active.id} · attempt ${active.attempt}",
                        style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = {
                        selectedRun = null; artifacts = null; artifactQuery = ""
                    }, enabled = !busy, modifier = Modifier.testTag("ci_close_selected_run")) {
                        Text("Close selected run")
                    }
                    if (artifacts == null && busy) Text("Loading artifacts for this run…")
                    Text("GitHub metadata is not a Devtool receipt, APK signature, or verified archive. " +
                        "CI archives can predate reruns; review evidence on GitHub.",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = artifactQuery, onValueChange = { artifactQuery = it.take(80) },
                        singleLine = true, modifier = Modifier.fillMaxWidth().testTag("ci_artifact_query"),
                        label = { Text("Filter artifacts by name or ID") })
                    if (artifactQuery.isNotEmpty()) TextButton(onClick = { artifactQuery = "" },
                        modifier = Modifier.testTag("ci_artifact_clear")) { Text("Clear artifact filter") }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = currentAttemptOnly, onClick = { currentAttemptOnly = true },
                            modifier = Modifier.testTag("ci_current_attempt"),
                            label = { Text("Current attempt") })
                        FilterChip(selected = !currentAttemptOnly, onClick = { currentAttemptOnly = false },
                            modifier = Modifier.testTag("ci_all_attempts"),
                            label = { Text("All artifacts") })
                    }
                }
                val attemptArtifacts = if (currentAttemptOnly)
                    CiArtifactFederation.currentAttempt(active, artifacts.orEmpty())
                    else artifacts.orEmpty()
                val visibleArtifacts = attemptArtifacts.filter { artifact ->
                    EcosystemPresentation.matches(artifactQuery, artifact.name, artifact.id.toString())
                }
                if (artifacts != null && visibleArtifacts.isEmpty()) item {
                    Text(if (artifactQuery.isNotBlank()) "No artifacts match this filter."
                        else if (currentAttemptOnly)
                            "No artifacts with current-run and attempt-bound names. View all for older or unclassified entries."
                        else "No accessible artifacts in this run")
                }
                items(visibleArtifacts, key = { it.id }) { artifact ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val inspection = CiArtifactFederation.inspect(active, artifact)
                            Text(artifact.name, style = MaterialTheme.typography.titleSmall)
                            Text(inspection.kind.label + " · " + when {
                                !inspection.belongsToRun -> "Unclassified run/attempt name"
                                !inspection.currentAttempt -> "Older attempt: inspect on GitHub"
                                !inspection.eventCompatible -> "Event type not independently admitted"
                                else -> "Run and current attempt name match"
                            }, style = MaterialTheme.typography.bodySmall)
                            Text("Artifact ${artifact.id} · ${artifact.bytes / 1024} KiB · " +
                                if (artifact.expired) "Expired" else "GitHub-hosted",
                                style = MaterialTheme.typography.bodySmall)
                            Text(if (inspection.hasPublishedDigest)
                                "GitHub-published archive SHA-256 (bytes NOT independently downloaded or checked)"
                                else "No published archive digest; metadata only",
                                style = MaterialTheme.typography.labelSmall)
                            OutlinedButton(onClick = {
                                runCatching { openGitHub(context, artifact.url) }
                                    .onFailure { message = "No browser available" }
                            }, enabled = !artifact.expired) { Text("View on GitHub") }
                            if (CiArtifactDownload.eligible(active, artifact)) {
                                OutlinedButton(onClick = {
                                    queueAction { it.enqueue(AppTransferQueue.ci(active, artifact)) }
                                }, enabled = !queueError,
                                    modifier = Modifier.testTag("ci_archive_download")) {
                                    Text("Queue and verify CI ZIP")
                                }
                            }
                        }
                    }
                }
            }
            items(filtered, key = { it.id }) { run ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Run ${run.id} · ${run.status}", style = MaterialTheme.typography.titleMedium)
                        Text("Source ${run.commit} · attempt ${run.attempt} · CI status is not a signing proof",
                            style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                selectedRun = run; artifacts = null; currentAttemptOnly = true
                                artifactQuery = ""
                                busy = true; message = ""
                                coroutine.launch {
                                    withContext(Dispatchers.IO) { runCatching {
                                        GitHubEcosystem.runArtifacts(run, context.applicationContext)
                                    } }.onSuccess { artifacts = it }.onFailure {
                                        message = it.message?.take(180) ?: "Artifact lookup unavailable"
                                    }
                                    busy = false
                                }
                            }, enabled = !busy) { Text("Inspect artifacts") }
                            OutlinedButton(onClick = {
                                runCatching { openGitHub(context, run.htmlUrl) }
                                    .onFailure { message = "No browser available" }
                            }) { Text("GitHub") }
                        }
                    }
                }
            }

        }
    }
}
