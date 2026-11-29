package io.github.mikeyphw.mmrl.lsposed

import io.github.mikeyphw.mmrl.shared.Sha256Digest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object ApkReviewBatchCases {
    private val signer = "a".repeat(64)
    private val baseline = ApkIdentity("org.example.module", 2, "2.0", 26, 36, setOf(signer), setOf("android.permission.INTERNET"), true, setOf("org.example.target"))
    private fun refusal(block: () -> Unit) = check(runCatching(block).isFailure)
    private fun root(block: (File) -> Unit) { val dir = Files.createTempDirectory("apk-review-test-").toFile(); try { block(dir) } finally { dir.deleteRecursively() } }
    private fun apk(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip -> entries.forEach { (name, value) -> zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry() } }
    }.toByteArray()
    private val bytes = apk("AndroidManifest.xml" to "fixture binary XML stand-in", "classes.dex" to "fixture dex")
    private fun stage(root: File, input: ByteArray = bytes, expected: String? = Sha256Digest.calculate(input).hex,
                      installed: ApkIdentity? = null, clock: () -> Long = { 1000L }, pkg: ApkIdentity = baseline) =
        ApkReview.stage(root, ByteArrayInputStream(input), expected, 36, pkg.packageName, { pkg }, { installed }, clock)
    private fun source(name: String) = QueuedSource("RELEASE", "$name.apk", bytes.size.toLong(), Sha256Digest.calculate(bytes).prefixed, tag = "v1")
    private fun queue(src: QueuedSource, state: QueueStatus = QueueStatus.SUCCEEDED) = QueueEntry(UUID.randomUUID().toString(), src, state,
        bytes = if (state == QueueStatus.SUCCEEDED) src.size else 0L, activityId = "transfer:${UUID.randomUUID()}")

    fun archiveAndDigest() = root { folder ->
        stage(folder).use { review -> check(review.bytes.digest == Sha256Digest.calculate(bytes)); check(review.identity == baseline) }
        refusal { stage(folder, expected = "b".repeat(64)) }
        refusal { stage(folder, input = apk("AndroidManifest.xml" to "manifest", "../escape" to "bad")) }
        refusal { stage(folder, input = apk("classes.dex" to "missing manifest")) }
        refusal { stage(folder, input = apk("AndroidManifest.xml" to "manifest", "bad" to "file", "bad/child" to "collision")) }
        refusal { stage(folder, input = byteArrayOf(1, 2, 3)) }
        check(folder.listFiles().orEmpty().isEmpty())
    }
    fun signerAndIdentity() = root { folder ->
        val old = baseline.copy(versionCode = 1, permissions = emptySet())
        stage(folder, installed = old).use { review ->
            check(review.risks.any { it.code == "PERMISSIONS" && it.acknowledgement })
            check(review.risks.any { it.code == "SIGNER" && !it.acknowledgement })
            val approval = review.approve(review.requiredAcknowledgements)
            refusal { review.consume(approval, old.copy(versionCode = 2)) }
        }
        refusal { stage(folder, installed = old.copy(signers = setOf("b".repeat(64)))) }
        refusal { stage(folder, installed = old.copy(versionCode = 3)) }
        refusal { stage(folder, pkg = baseline.copy(minSdk = 37)) }
        refusal { stage(folder, pkg = baseline.copy(split = true)) }
        refusal { ApkReviewPolicy.findings(baseline, null, 36, "org.other.package") }
    }
    fun approvalOwnershipExpiryAndTampering() = root { folder ->
        stage(folder).use { first -> stage(folder).use { second ->
            refusal { first.approve(emptySet()) }
            val approved = first.approve(first.requiredAcknowledgements)
            refusal { second.consume(approved, null) }
            refusal { first.approve(first.requiredAcknowledgements) }
            check(first.consume(approved, null) == first.file)
            refusal { first.consume(approved, null) }
        } }
        var now = 1000L
        stage(folder, clock = { now }).use { review -> val approval = review.approve(review.requiredAcknowledgements); now += 600001; refusal { review.consume(approval, null) } }
        stage(folder).use { review ->
            val approval = review.approve(review.requiredAcknowledgements)
            check(review.file.setWritable(true)); review.file.appendBytes(byteArrayOf(42)); refusal { review.consume(approval, null) }
        }
    }
    fun batchFailureIsolation() = root { folder ->
        ApkBatchJournal(File(folder, "journal")).use { log ->
            refusal { log.plan(emptyList()) }; refusal { log.plan(listOf(source("a"), source("a"))) }
            refusal { log.plan(listOf(source("a").copy(name = "evidence.zip"))) }
            val batch = log.plan(listOf(source("a"), source("b"), source("c")))
            refusal { log.plan(listOf(source("a"))) }
            val rows = log.snapshot().items.filter { it.batch == batch }; val a = rows[0]; val b = rows[1]; val c = rows[2]
            log.bind(a.id, queue(a.source)); log.bind(b.id, queue(b.source, QueueStatus.FAILED)); log.cancel(c.id)
            check(log.snapshot().items.map { it.state } == listOf(ApkBatchState.READY, ApkBatchState.DOWNLOAD_FAILED, ApkBatchState.CANCELLED))
            check(log.retain(a.source)); check(!log.retain(c.source)); log.prepareDownloadRetry(c.id); check(log.retain(c.source))
            log.review(a.id); log.reviewFailed(a.id); check(log.snapshot().items.first().state == ApkBatchState.REVIEW_FAILED)
            log.review(a.id); log.reviewCancelled(a.id); check(log.snapshot().items.first().state == ApkBatchState.READY)
        }
    }
    fun durableInstallAndNoUnknownRetry() = root { folder ->
        val dir = File(folder, "journal"); lateinit var id: String; lateinit var receiptId: String
        ApkBatchJournal(dir).use { log ->
            log.plan(listOf(source("a"))); val row = log.snapshot().items.single(); id = row.id
            log.bind(id, queue(row.source)); log.review(id)
            stage(File(folder, "review")).use { review ->
                val receipt = log.begin(review, id); receiptId = receipt.id
                refusal { log.begin(review, "") }; log.attachSession(receipt.id, 12); log.update(receipt.id, ApkInstallState.COMMIT_INTENT)
                log.update(receipt.id, ApkInstallState.CONFIRMATION_REQUIRED)
            }
        }
        ApkBatchJournal(dir).use { log ->
            check(log.snapshot().items.single().state == ApkBatchState.INSTALL_PENDING)
            log.update(receiptId, ApkInstallState.UNKNOWN)
            log.update(receiptId, ApkInstallState.CONFIRMATION_REQUIRED) // exact pending callback can restore a lost prompt
            log.update(receiptId, ApkInstallState.UNKNOWN)
            refusal { log.prepareInstallRetry(id) }; refusal { log.cancel(id) }
            stage(File(folder, "review")).use { review -> refusal { log.begin(review, "") } }
            log.update(receiptId, ApkInstallState.RECONCILED)
            check(log.snapshot().items.single().state == ApkBatchState.RECONCILED)
            refusal { log.update(receiptId, ApkInstallState.INSTALLED) }; refusal { log.prepareInstallRetry(id) }
        }
        ApkBatchJournal(dir).use { log -> check(log.snapshot().receipts.single().state == ApkInstallState.RECONCILED) }
    }
    fun duplicatePackageAndKnownRetry() = root { folder ->
        ApkBatchJournal(File(folder, "journal")).use { log ->
            log.plan(listOf(source("a"), source("b"))); val (a, b) = log.snapshot().items
            log.bind(a.id, queue(a.source)); log.bind(b.id, queue(b.source)); log.review(a.id)
            stage(File(folder, "review")).use { review ->
                val receipt = log.begin(review, a.id); log.attachSession(receipt.id, 3); log.update(receipt.id, ApkInstallState.COMMIT_INTENT); log.update(receipt.id, ApkInstallState.FAILED)
                log.review(b.id); refusal { log.begin(review, b.id) }; log.reviewCancelled(b.id)
                log.prepareInstallRetry(a.id); log.review(a.id)
            }
            stage(File(folder, "review")).use { review ->
                val retry = log.begin(review, a.id); log.attachSession(retry.id, 4); log.update(retry.id, ApkInstallState.COMMIT_INTENT); log.update(retry.id, ApkInstallState.INSTALLED)
            }
            check(log.snapshot().receipts.size == 2); check(log.snapshot().items.first().state == ApkBatchState.INSTALLED)
            refusal { log.prepareInstallRetry(a.id) }
        }
    }
}
fun main() {
    listOf(ApkReviewBatchCases::archiveAndDigest, ApkReviewBatchCases::signerAndIdentity,
        ApkReviewBatchCases::approvalOwnershipExpiryAndTampering, ApkReviewBatchCases::batchFailureIsolation,
        ApkReviewBatchCases::durableInstallAndNoUnknownRetry, ApkReviewBatchCases::duplicatePackageAndKnownRetry).forEach { it(); println("APK_REVIEW_BATCH_PASS ${it.name}") }
}
