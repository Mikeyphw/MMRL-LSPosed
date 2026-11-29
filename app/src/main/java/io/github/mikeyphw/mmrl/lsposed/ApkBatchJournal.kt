package io.github.mikeyphw.mmrl.lsposed

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

internal enum class ApkBatchState { PLANNED, DOWNLOADING, READY, REVIEWING, REVIEW_FAILED, INTERRUPTED, DOWNLOAD_FAILED, CANCELLED, INSTALL_PENDING, INSTALLED, INSTALL_FAILED, UNKNOWN, RECONCILED }
internal data class ApkBatchItem(val id: String, val batch: String, val source: QueuedSource,
    val state: ApkBatchState = ApkBatchState.PLANNED, val queueId: String = "", val activityId: String = "",
    val packageName: String = "", val installId: String = "") {
    init {
        require(ID.matches(id) && ID.matches(batch) && (queueId.isEmpty() || ID.matches(queueId)))
        require(source.kind == "RELEASE" && source.name.endsWith(".apk", true))
        require(activityId.isEmpty() || Regex("transfer:[a-f0-9-]{36}").matches(activityId))
        require(packageName.isEmpty() || ApkIdentity.PACKAGE.matches(packageName) && packageName.length <= 255)
        require(installId.isEmpty() || ID.matches(installId))
        require(state !in setOf(ApkBatchState.DOWNLOADING, ApkBatchState.READY, ApkBatchState.REVIEWING, ApkBatchState.REVIEW_FAILED, ApkBatchState.INSTALL_PENDING, ApkBatchState.INSTALLED, ApkBatchState.INSTALL_FAILED, ApkBatchState.UNKNOWN, ApkBatchState.RECONCILED) || queueId.isNotEmpty())
        require(state !in setOf(ApkBatchState.INSTALL_PENDING, ApkBatchState.INSTALLED, ApkBatchState.INSTALL_FAILED, ApkBatchState.UNKNOWN, ApkBatchState.RECONCILED) || installId.isNotEmpty() && packageName.isNotEmpty())
    }
    val terminal: Boolean get() = state in setOf(ApkBatchState.CANCELLED, ApkBatchState.INSTALLED, ApkBatchState.INSTALL_FAILED, ApkBatchState.RECONCILED)
    companion object { val ID = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}") }
}
internal enum class ApkInstallState { PREPARING, COMMIT_INTENT, CONFIRMATION_REQUIRED, INSTALLED, FAILED, CANCELLED, UNKNOWN, RECONCILED }
internal data class ApkInstallReceipt(val id: String, val batchItem: String, val packageName: String,
    val sha256: String, val versionCode: Long, val signerHashes: Set<String>, val sessionId: Int, val state: ApkInstallState,
    val created: Long) {
    init {
        require(ApkBatchItem.ID.matches(id) && (batchItem.isEmpty() || ApkBatchItem.ID.matches(batchItem)))
        require(ApkIdentity.PACKAGE.matches(packageName) && packageName.length <= 255 && Regex("[a-f0-9]{64}").matches(sha256) && versionCode >= 0 && sessionId >= -1 && created > 0)
        require(signerHashes.size in 1..16 && signerHashes.all { Regex("[a-f0-9]{64}").matches(it) })
        require(state != ApkInstallState.COMMIT_INTENT && state != ApkInstallState.CONFIRMATION_REQUIRED && state != ApkInstallState.INSTALLED || sessionId >= 0)
    }
    val unresolved get() = state in setOf(ApkInstallState.PREPARING, ApkInstallState.COMMIT_INTENT, ApkInstallState.CONFIRMATION_REQUIRED, ApkInstallState.UNKNOWN)
}
internal data class ApkJournalSnapshot(val items: List<ApkBatchItem>, val receipts: List<ApkInstallReceipt>)

/** One application process owns this private, crash-safe journal. No automatic installation or retry on read. */
internal class ApkBatchJournal(private val root: File) : AutoCloseable {
    private val file = File(root, "apk-journal-v1.dat")
    private val channel: FileChannel
    private val lock: java.nio.channels.FileLock
    private var data: ApkJournalSnapshot
    private var fault = false
    private var closed = false
    init {
        TransferPublication.prepare(root)
        channel = FileChannel.open(File(root, "journal.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        lock = try { checkNotNull(channel.tryLock()) } catch (e: Throwable) { channel.close(); throw e }
        try {
            data = read()
            val recovered = data.copy(items = data.items.map { if (it.state == ApkBatchState.REVIEWING) it.copy(state = ApkBatchState.INTERRUPTED) else it })
            if (recovered != data) commit(recovered)
        } catch (e: Throwable) { lock.release(); channel.close(); throw e }
    }
    private fun validate(s: ApkJournalSnapshot) {
        require(s.items.size <= 256 && s.receipts.size <= 512)
        require(s.items.map { it.id }.distinct().size == s.items.size && s.receipts.map { it.id }.distinct().size == s.receipts.size)
        require(s.items.filterNot { it.terminal }.map { it.source }.distinct().size == s.items.count { !it.terminal })
        require(s.receipts.filter { it.unresolved }.map { it.packageName }.distinct().size == s.receipts.count { it.unresolved })
        require(s.receipts.filter { it.sessionId >= 0 }.map { it.sessionId }.distinct().size == s.receipts.count { it.sessionId >= 0 })
        s.receipts.filter { it.batchItem.isNotEmpty() }.forEach { receipt -> require(s.items.singleOrNull { it.id == receipt.batchItem && (!receipt.unresolved || it.installId == receipt.id) } != null) }
        s.items.filter { it.installId.isNotEmpty() }.forEach { item -> require(s.receipts.singleOrNull { it.id == item.installId && it.batchItem == item.id && it.packageName == item.packageName } != null) }
    }
    private fun read(): ApkJournalSnapshot {
        if (!TransferPublication.exists(file)) return ApkJournalSnapshot(emptyList(), emptyList())
        require(TransferPublication.safeRegular(root, file) && file.length() in 1..1_048_576L)
        return DataInputStream(file.inputStream().buffered()).use { input ->
            require(input.readInt() == 0x4d344335)
            val count = input.readInt(); require(count in 0..256)
            val items = List(count) {
                val id = input.readUTF(); val batch = input.readUTF()
                val source = QueuedSource("RELEASE", input.readUTF(), input.readLong(), input.readUTF(), tag = input.readUTF())
                ApkBatchItem(id, batch, source, ApkBatchState.valueOf(input.readUTF()), input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF())
            }
            val rc = input.readInt(); require(rc in 0..512)
            val receipts = List(rc) {
                val id = input.readUTF(); val item = input.readUTF(); val pkg = input.readUTF(); val hash = input.readUTF(); val version = input.readLong()
                val n = input.readInt(); require(n in 1..16); val signers = List(n) { input.readUTF() }.toSet(); require(signers.size == n)
                ApkInstallReceipt(id, item, pkg, hash, version, signers, input.readInt(), ApkInstallState.valueOf(input.readUTF()), input.readLong())
            }
            require(input.read() == -1); ApkJournalSnapshot(items, receipts).also(::validate)
        }
    }
    private fun commit(next: ApkJournalSnapshot) {
        check(!fault && !closed) { "APK journal unavailable; restart for reconciliation" }
        validate(next)
        if (TransferPublication.exists(file)) require(TransferPublication.safeRegular(root, file))
        val temp = File.createTempFile(".apk-journal-", ".tmp", root)
        try {
            FileOutputStream(temp).use { raw ->
                val out = DataOutputStream(raw.buffered()); out.writeInt(0x4d344335); out.writeInt(next.items.size)
                next.items.forEach { row ->
                    out.writeUTF(row.id); out.writeUTF(row.batch); out.writeUTF(row.source.name); out.writeLong(row.source.size); out.writeUTF(row.source.digest); out.writeUTF(row.source.tag)
                    out.writeUTF(row.state.name); out.writeUTF(row.queueId); out.writeUTF(row.activityId); out.writeUTF(row.packageName); out.writeUTF(row.installId)
                }
                out.writeInt(next.receipts.size); next.receipts.forEach { row ->
                    out.writeUTF(row.id); out.writeUTF(row.batchItem); out.writeUTF(row.packageName); out.writeUTF(row.sha256); out.writeLong(row.versionCode); out.writeInt(row.signerHashes.size); row.signerHashes.sorted().forEach(out::writeUTF); out.writeInt(row.sessionId); out.writeUTF(row.state.name); out.writeLong(row.created)
                }
                out.flush(); raw.fd.sync()
            }
            require(temp.length() <= 1_048_576L)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            FileChannel.open(root.toPath(), StandardOpenOption.READ).use { it.force(true) }
            data = next
        } catch (e: Throwable) { fault = true; throw e } finally { temp.delete() }
    }
    @Synchronized fun snapshot(): ApkJournalSnapshot { check(!fault && !closed); return data.copy(items = data.items.toList(), receipts = data.receipts.toList()) }
    @Synchronized fun plan(sources: List<QueuedSource>): String {
        require(sources.size in 1..32 && sources.distinct().size == sources.size && sources.all { it.kind == "RELEASE" && it.name.endsWith(".apk", true) })
        require(data.items.none { !it.terminal && it.source in sources }) { "Source already belongs to an unfinished batch" }
        val id = UUID.randomUUID().toString()
        commit(data.copy(items = data.items + sources.map { ApkBatchItem(UUID.randomUUID().toString(), id, it) })); return id
    }
    @Synchronized fun bind(id: String, row: QueueEntry) {
        val item = data.items.single { it.id == id }; require(item.source == row.source && item.state in setOf(ApkBatchState.PLANNED, ApkBatchState.INTERRUPTED, ApkBatchState.DOWNLOAD_FAILED, ApkBatchState.DOWNLOADING) && (item.queueId.isEmpty() || item.queueId == row.id))
        commit(data.copy(items = data.items.map { if (it.id == id) it.copy(queueId = row.id, state = ApkBatchState.DOWNLOADING) else it }))
        sync(listOf(row), only = id)
    }
    @Synchronized fun sync(queue: List<QueueEntry>, only: String? = null) {
        val next = data.items.map { item ->
            if (only != null && only != item.id || item.state !in setOf(ApkBatchState.DOWNLOADING, ApkBatchState.INTERRUPTED, ApkBatchState.DOWNLOAD_FAILED, ApkBatchState.READY)) item else {
                val row = queue.singleOrNull { it.id == item.queueId && it.source == item.source }
                if (row == null) item.copy(state = ApkBatchState.INTERRUPTED) else item.copy(activityId = row.activityId, state = when (row.state) {
                    QueueStatus.SUCCEEDED -> ApkBatchState.READY
                    QueueStatus.FAILED -> ApkBatchState.DOWNLOAD_FAILED
                    QueueStatus.CANCELLED -> ApkBatchState.CANCELLED
                    QueueStatus.INTERRUPTED -> ApkBatchState.INTERRUPTED
                    else -> ApkBatchState.DOWNLOADING
                })
            }
        }
        if (next != data.items) commit(data.copy(items = next))
    }
    @Synchronized fun retain(source: QueuedSource): Boolean = data.items.any { !it.terminal && it.source == source }
    @Synchronized fun prepareDownloadRetry(id: String) {
        val row = data.items.single { it.id == id }
        if (row.state == ApkBatchState.CANCELLED) {
            require(row.installId.isEmpty() && data.items.none { it.id != id && !it.terminal && it.source == row.source })
            commit(data.copy(items = data.items.map { if (it.id == id) it.copy(state = ApkBatchState.PLANNED, queueId = "", activityId = "") else it }))
        } else require(row.state in setOf(ApkBatchState.PLANNED, ApkBatchState.INTERRUPTED, ApkBatchState.DOWNLOAD_FAILED))
    }
    @Synchronized fun review(id: String) = changeItem(id, setOf(ApkBatchState.READY, ApkBatchState.REVIEW_FAILED), ApkBatchState.REVIEWING)
    @Synchronized fun reviewFailed(id: String) = changeItem(id, setOf(ApkBatchState.REVIEWING), ApkBatchState.REVIEW_FAILED)
    @Synchronized fun prepareInstallRetry(id: String) {
        val row = data.items.single { it.id == id }
        require(row.state == ApkBatchState.INSTALL_FAILED && data.receipts.single { it.id == row.installId }.state in setOf(ApkInstallState.FAILED, ApkInstallState.CANCELLED))
        require(data.items.none { it.id != id && !it.terminal && it.source == row.source })
        commit(data.copy(items = data.items.map { if (it.id == id) it.copy(state = ApkBatchState.READY, installId = "") else it }))
    }
    @Synchronized fun reviewCancelled(id: String) = changeItem(id, setOf(ApkBatchState.REVIEWING), ApkBatchState.READY)
    @Synchronized fun cancel(id: String) = changeItem(id, setOf(ApkBatchState.PLANNED, ApkBatchState.READY, ApkBatchState.REVIEWING, ApkBatchState.REVIEW_FAILED, ApkBatchState.INTERRUPTED, ApkBatchState.DOWNLOAD_FAILED), ApkBatchState.CANCELLED)
    private fun changeItem(id: String, from: Set<ApkBatchState>, to: ApkBatchState) {
        require(data.items.single { it.id == id }.state in from)
        commit(data.copy(items = data.items.map { if (it.id == id) it.copy(state = to) else it }))
    }
    @Synchronized fun begin(review: ApkReview, batchItem: String): ApkInstallReceipt {
        val pkg = review.identity.packageName
        require(data.receipts.none { it.unresolved && it.packageName == pkg }) { "Unresolved installer outcome for package" }
        if (batchItem.isNotEmpty()) {
            val row = data.items.single { it.id == batchItem }; require(row.state == ApkBatchState.REVIEWING && row.source.digest == review.bytes.digest.prefixed && (row.packageName.isEmpty() || row.packageName == pkg))
            require(data.items.none { it.batch == row.batch && it.id != row.id && it.packageName == pkg }) { "Duplicate package in batch" }
        }
        val receipt = ApkInstallReceipt(UUID.randomUUID().toString(), batchItem, pkg, review.bytes.digest.hex, review.identity.versionCode, review.identity.signers, -1, ApkInstallState.PREPARING, System.currentTimeMillis().coerceAtLeast(1))
        commit(data.copy(receipts = data.receipts + receipt, items = data.items.map { if (it.id == batchItem) it.copy(state = ApkBatchState.INSTALL_PENDING, packageName = pkg, installId = receipt.id) else it })); return receipt
    }
    @Synchronized fun attachSession(id: String, session: Int) {
        val row = data.receipts.single { it.id == id }; require(row.state == ApkInstallState.PREPARING && row.sessionId == -1 && session >= 0)
        commit(data.copy(receipts = data.receipts.map { if (it.id == id) it.copy(sessionId = session) else it }))
    }
    @Synchronized fun update(id: String, state: ApkInstallState) {
        val row = data.receipts.single { it.id == id }
        val allowed = when (row.state) {
            ApkInstallState.PREPARING -> setOf(ApkInstallState.COMMIT_INTENT, ApkInstallState.FAILED, ApkInstallState.CANCELLED, ApkInstallState.UNKNOWN)
            ApkInstallState.COMMIT_INTENT -> setOf(ApkInstallState.CONFIRMATION_REQUIRED, ApkInstallState.INSTALLED, ApkInstallState.FAILED, ApkInstallState.CANCELLED, ApkInstallState.UNKNOWN)
            ApkInstallState.CONFIRMATION_REQUIRED -> setOf(ApkInstallState.INSTALLED, ApkInstallState.FAILED, ApkInstallState.CANCELLED, ApkInstallState.UNKNOWN)
            ApkInstallState.UNKNOWN -> setOf(ApkInstallState.CONFIRMATION_REQUIRED, ApkInstallState.RECONCILED, ApkInstallState.INSTALLED, ApkInstallState.FAILED, ApkInstallState.CANCELLED)
            else -> emptySet()
        }
        if (row.state == state) return
        require(state in allowed)
        val itemState = when (state) {
            ApkInstallState.INSTALLED -> ApkBatchState.INSTALLED
            ApkInstallState.FAILED, ApkInstallState.CANCELLED -> ApkBatchState.INSTALL_FAILED
            ApkInstallState.UNKNOWN -> ApkBatchState.UNKNOWN
            ApkInstallState.RECONCILED -> ApkBatchState.RECONCILED
            else -> ApkBatchState.INSTALL_PENDING
        }
        commit(data.copy(receipts = data.receipts.map { if (it.id == id) it.copy(state = state) else it }, items = data.items.map { if (it.installId == id) it.copy(state = itemState) else it }))
    }
    @Synchronized override fun close() { if (!closed) { closed = true; try { lock.release() } finally { channel.close() } } }
}
