package io.github.mikeyphw.mmrl.lsposed

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import io.github.mikeyphw.mmrl.shared.Sha256Digest
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Parse archive metadata only; Android's installer remains the final signature and compatibility authority. */
internal object AndroidApkInspector {
    @Suppress("DEPRECATION") private val flags get() = PackageManager.GET_META_DATA or PackageManager.GET_PERMISSIONS or
        (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
    @Suppress("DEPRECATION") private fun identity(info: PackageInfo, archive: File?): ApkIdentity {
        val app = requireNotNull(info.applicationInfo)
        val certs = if (Build.VERSION.SDK_INT >= 28) requireNotNull(info.signingInfo).apkContentsSigners else info.signatures
        val signers = requireNotNull(certs).map { Sha256Digest.calculate(it.toByteArray()).hex }.toSet()
        val meta = app.metaData
        var module = meta?.containsKey("xposedmodule") == true || meta?.containsKey("xposedminversion") == true
        val scopes = linkedSetOf<String>()
        fun addScope(raw: String) { val clean = raw.trim(); if (clean.isNotEmpty() && !clean.startsWith('#')) { require(clean.length <= 255 && ApkIdentity.NAME.matches(clean)); scopes.add(clean); require(scopes.size <= 256) } }
        (meta?.get("xposedscope") as? String)?.split(';', ',', '\n')?.forEach(::addScope)
        if (archive != null) ZipFile(archive).use { zip ->
            module = module || listOf("assets/xposed_init", "META-INF/xposed/java_init.list", "META-INF/xposed/native_init.list").any { zip.getEntry(it) != null }
            val entry = zip.getEntry("META-INF/xposed/scope.list")
            if (entry != null) {
                require(!entry.isDirectory && entry.size in 0..16384)
                val content = zip.getInputStream(entry).use { stream -> val bytes = ByteArray(entry.size.toInt()); java.io.DataInputStream(stream).readFully(bytes); require(stream.read() == -1); bytes }.decodeToString(throwOnInvalidSequence = true)
                content.lineSequence().forEach(::addScope)
            }
        }
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return ApkIdentity(info.packageName, version, info.versionName.orEmpty(), app.minSdkVersion, app.targetSdkVersion, signers,
            info.requestedPermissions.orEmpty().toSet(), module, scopes, !info.splitNames.isNullOrEmpty() && archive != null)
    }
    @Suppress("DEPRECATION") fun parse(context: Context, apk: File): ApkIdentity = identity(
        requireNotNull(context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)) { "Android refused APK manifest or signing information" }, apk)
    @Suppress("DEPRECATION") fun installed(context: Context, pkg: String): ApkIdentity? = try {
        identity(context.packageManager.getPackageInfo(pkg, flags), null)
    } catch (_: PackageManager.NameNotFoundException) { null }
}

/** Private application-owned journal and session callback; no Vector or root authority. */
internal object ApkInstallHandoff {
    private var journal: ApkBatchJournal? = null
    private var namespace: File? = null
    private val confirmation = mutableMapOf<String, Intent>()
    @Synchronized fun get(context: Context): ApkBatchJournal {
        val app = context.applicationContext ?: context; val root = app.filesDir.canonicalFile
        journal?.let { require(namespace == root); return it }
        val opened = ApkBatchJournal(File(root, "apk-install-journal"))
        try {
            opened.snapshot().receipts.filter { it.unresolved && it.state != ApkInstallState.UNKNOWN }.forEach { row ->
                // Reading Activity never abandons, commits or recreates an installer session.
                opened.update(row.id, ApkInstallState.UNKNOWN)
            }
            // Unapproved private snapshots from an earlier process have no retained authority.
            val reviewRoot = File(root, "apk-private-review")
            if (reviewRoot.isDirectory && reviewRoot.canonicalFile == reviewRoot.absoluteFile) {
                reviewRoot.listFiles().orEmpty().filter { ApkBatchItem.ID.matches(it.name) && it.isDirectory && it.canonicalFile == it.absoluteFile }.forEach { dir ->
                    val apk = File(dir, "review.apk")
                    if (dir.listFiles()?.toList() == listOf(apk) && TransferPublication.safeRegular(dir, apk)) { apk.delete(); dir.delete() }
                }
            }
        } catch (e: Throwable) { opened.close(); throw e }
        journal = opened; namespace = root; return opened
    }
    fun stage(context: Context, input: InputStream, expected: String?, expectedPackage: String? = null): ApkReview = input.use {
        get(context)
        ApkReview.stage(File(context.filesDir, "apk-private-review"), it, expected, Build.VERSION.SDK_INT, expectedPackage,
            { apk -> AndroidApkInspector.parse(context, apk) }, { pkg -> AndroidApkInspector.installed(context, pkg) })
    }
    @Synchronized fun reconcile(context: Context, id: String) {
        val log = get(context); val row = log.snapshot().receipts.single { it.id == id }
        require(row.state == ApkInstallState.UNKNOWN)
        val sessions = context.packageManager.packageInstaller.mySessions
        require(sessions.none { it.sessionId == row.sessionId || it.appPackageName == row.packageName || it.appPackageName == null }) { "An installer session is still pending; resolve it in Android first" }
        log.update(id, ApkInstallState.RECONCILED)
    }
    /** Explicit cancellation of only the exact app-owned session. A raced install remains UNKNOWN. */
    @Synchronized fun cancelPending(context: Context, id: String) {
        val log = get(context); val row = log.snapshot().receipts.single { it.id == id }
        require(row.unresolved && row.sessionId >= 0)
        val installer = context.packageManager.packageInstaller
        val session = installer.mySessions.singleOrNull { it.sessionId == row.sessionId }
        require(session != null && session.appPackageName == row.packageName) { "Exact owned installer session unavailable" }
        if (row.state != ApkInstallState.UNKNOWN) log.update(id, ApkInstallState.UNKNOWN)
        confirmation.remove(id)
        installer.abandonSession(row.sessionId)
        require(installer.mySessions.none { it.sessionId == row.sessionId }) { "Android still reports the session; inspect before reconciliation" }
        // No success, rollback or retry claim from abandonSession alone.
    }
    fun reviewSaved(context: Context, saved: VerifiedDownload.Saved): ApkReview {
        require(saved.file.name.endsWith(".apk", true) && VerifiedDownload.recheckSaved(context, saved)) { "Saved APK or receipt changed" }
        return stage(context, saved.file.inputStream(), saved.sha256)
    }
    @Synchronized fun pending(id: String): Boolean = confirmation.containsKey(id)
    @Synchronized fun takeConfirmation(id: String): Intent? = confirmation.remove(id)
    @Synchronized fun submit(context: Context, review: ApkReview, approval: ApkReview.Approval, batchItem: String): String {
        val app = context.applicationContext ?: context
        require(app.packageManager.canRequestPackageInstalls()) { "Allow APK installation from this app in Android settings, then review again" }
        require(app.packageManager.packageInstaller.mySessions.none { it.appPackageName == review.identity.packageName || it.appPackageName == null }) { "An installer session already exists; reconcile in Android first" }
        val file = review.consume(approval, AndroidApkInspector.installed(app, review.identity.packageName))
        val log = get(app); val receipt = log.begin(review, batchItem)
        val installer = app.packageManager.packageInstaller
        var sessionId = -1; var commitIntent = false
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(review.identity.packageName); setSize(review.bytes.bytes)
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            sessionId = installer.createSession(params); log.attachSession(receipt.id, sessionId)
            installer.openSession(sessionId).use { session ->
                val digest = MessageDigest.getInstance("SHA-256"); var copied = 0L
                file.inputStream().use { input -> session.openWrite("base.apk", 0L, review.bytes.bytes).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) { val n = input.read(buf); if (n == -1) break; require(n in 1..buf.size && n <= review.bytes.bytes - copied); out.write(buf, 0, n); digest.update(buf, 0, n); copied += n }
                    require(copied == review.bytes.bytes && digest.digest().joinToString("") { "%02x".format(it) } == review.bytes.digest.hex) { "Staged APK changed before session write" }
                    session.fsync(out)
                } }
                require(AndroidApkInspector.parse(app, file) == review.identity) { "APK identity changed" }
                val intent = Intent(app, ApkInstallResultReceiver::class.java).setAction(ACTION)
                    .setData(Uri.parse("mmrl-apk://result/${receipt.id}"))
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val result = PendingIntent.getBroadcast(app, sessionId, intent, flags)
                log.update(receipt.id, ApkInstallState.COMMIT_INTENT); commitIntent = true
                session.commit(result.intentSender)
            }
            return receipt.id
        } catch (e: Throwable) {
            val abandoned = !commitIntent && sessionId >= 0 && runCatching { installer.abandonSession(sessionId) }.isSuccess
            log.update(receipt.id, if (commitIntent || sessionId >= 0 && !abandoned) ApkInstallState.UNKNOWN else ApkInstallState.FAILED)
            throw e
        } finally { review.close() }
    }
    @Synchronized fun receive(context: Context, intent: Intent) {
        if (intent.action != ACTION || intent.data?.scheme != "mmrl-apk" || intent.data?.host != "result") return
        val id = intent.data?.lastPathSegment ?: return
        if (!ApkBatchItem.ID.matches(id)) return
        val log = get(context); val row = log.snapshot().receipts.singleOrNull { it.id == id } ?: return
        if (row.sessionId < 0 || intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != row.sessionId || !row.unresolved || row.state == ApkInstallState.PREPARING) return
        val pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME); if (pkg != null && pkg != row.packageName) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Only a foreground user action may launch this system-provided confirmation.
                @Suppress("DEPRECATION") val action = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                if (row.state in setOf(ApkInstallState.COMMIT_INTENT, ApkInstallState.CONFIRMATION_REQUIRED, ApkInstallState.UNKNOWN) && context.packageManager.packageInstaller.mySessions.any { it.sessionId == row.sessionId && it.appPackageName == row.packageName }) {
                    log.update(id, ApkInstallState.CONFIRMATION_REQUIRED); confirmation[id] = action
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                val installed = AndroidApkInspector.installed(context, row.packageName)
                log.update(id, if (installed != null && installed.versionCode == row.versionCode && installed.signers == row.signerHashes) ApkInstallState.INSTALLED else ApkInstallState.UNKNOWN)
                confirmation.remove(id)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> { log.update(id, ApkInstallState.CANCELLED); confirmation.remove(id) }
            in setOf(PackageInstaller.STATUS_FAILURE, PackageInstaller.STATUS_FAILURE_BLOCKED, PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE, PackageInstaller.STATUS_FAILURE_INVALID, PackageInstaller.STATUS_FAILURE_STORAGE) -> {
                log.update(id, ApkInstallState.FAILED); confirmation.remove(id)
            }
        }
    }
    const val ACTION = "io.github.mikeyphw.mmrl.lsposed.APK_INSTALL_RESULT"
}
class ApkInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread { try { ApkInstallHandoff.receive(context, intent) } catch (_: Exception) {
            // A missing or unreadable receipt is not installation success. Recovery retains UNKNOWN.
            android.util.Log.w("MMRL-ApkInstall", "Installer receipt reconciliation refused")
        } finally { pending.finish() } }.start()
    }
}

/** All network admissions are explicit UI actions, never journal startup or a receiver callback. */
internal object ApkBatchActions {
    fun snapshot(context: Context): ApkJournalSnapshot {
        val queue = AppTransferQueue.get(context).snapshot(); val journal = ApkInstallHandoff.get(context)
        journal.sync(queue); return journal.snapshot()
    }
    fun plan(context: Context, sources: List<QueuedSource>): String = ApkInstallHandoff.get(context).plan(sources)
    fun queue(context: Context, id: String) {
        val journal = ApkInstallHandoff.get(context); journal.prepareDownloadRetry(id); val item = journal.snapshot().items.single { it.id == id }
        val queue = AppTransferQueue.get(context)
        val qid = queue.enqueue(item.source)
        var row = queue.snapshot().single { it.id == qid }
        if (row.state in setOf(QueueStatus.FAILED, QueueStatus.CANCELLED, QueueStatus.INTERRUPTED)) { queue.retry(qid); row = queue.snapshot().single { it.id == qid } }
        journal.bind(id, row)
    }
    fun cancel(context: Context, id: String) {
        val journal = ApkInstallHandoff.get(context); val item = journal.snapshot().items.single { it.id == id }
        if (item.state == ApkBatchState.DOWNLOADING) {
            val queue = AppTransferQueue.get(context); queue.cancel(item.queueId); journal.sync(queue.snapshot())
        } else journal.cancel(id)
    }
    fun review(context: Context, id: String): ApkReview {
        val journal = ApkInstallHandoff.get(context)
        if (journal.snapshot().items.single { it.id == id }.state == ApkBatchState.INSTALL_FAILED) journal.prepareInstallRetry(id)
        val item = snapshot(context).items.single { it.id == id }
        journal.review(id)
        try {
            val row = AppTransferQueue.get(context).snapshot().single { it.id == item.queueId && it.source == item.source }
            return ApkInstallHandoff.reviewSaved(context, requireNotNull(AppTransferQueue.findRelease(context, row)))
        } catch (e: Throwable) { journal.reviewFailed(id); throw e }
    }
}
