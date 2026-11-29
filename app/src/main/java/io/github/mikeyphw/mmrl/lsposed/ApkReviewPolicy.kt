package io.github.mikeyphw.mmrl.lsposed

import io.github.mikeyphw.mmrl.shared.Sha256Digest
import io.github.mikeyphw.mmrl.shared.StreamDigest
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipFile

internal data class ApkIdentity(
    val packageName: String, val versionCode: Long, val versionName: String,
    val minSdk: Int, val targetSdk: Int, val signers: Set<String>, val permissions: Set<String>,
    val module: Boolean, val scopes: Set<String>, val split: Boolean = false,
) {
    init {
        require(PACKAGE.matches(packageName) && packageName.length <= 255 && versionCode >= 0)
        require(minSdk > 0 && targetSdk > 0 && versionName.length <= 256 && versionName.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() })
        require(signers.size in 1..16 && signers.all { Sha256Digest.parse(it)?.hex == it })
        require(permissions.size <= 512 && scopes.size <= 256 && (permissions + scopes).all { it.length <= 255 && NAME.matches(it) })
    }
    companion object {
        val PACKAGE = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
        val NAME = Regex("[A-Za-z0-9_.:-]+")
    }
}
internal data class ApkRisk(val code: String, val detail: String, val acknowledgement: Boolean)

/** Conservative signer equality: key rotation is not inferred from an arbitrary APK lineage. */
internal object ApkReviewPolicy {
    fun findings(candidate: ApkIdentity, installed: ApkIdentity?, sdk: Int, expectedPackage: String?): List<ApkRisk> {
        require(!candidate.split) { "Split APKs require a separate reviewed installation route" }
        require(candidate.minSdk <= sdk) { "APK requires a newer Android SDK" }
        require(expectedPackage == null || candidate.packageName == expectedPackage) { "Unexpected APK package" }
        if (installed != null) {
            require(installed.packageName == candidate.packageName && installed.signers == candidate.signers) { "Installed signer mismatch; key rotation requires a separate review" }
            require(candidate.versionCode >= installed.versionCode) { "APK downgrade refused" }
        }
        return buildList {
            add(ApkRisk("PUBLISHER", "APK metadata and hash do not establish publisher trust or safe module behavior.", true))
            add(ApkRisk("SIGNER", if (installed == null) "No installed signing identity to compare." else "Exact current signer set matches installed application.", installed == null))
            if (candidate.module) add(ApkRisk("HOOKS", "Module may execute code in other apps if separately enabled. Installation does not enable it or alter scopes.", true))
            val extra = candidate.permissions - installed?.permissions.orEmpty()
            if (extra.isNotEmpty()) add(ApkRisk("PERMISSIONS", "New requested permissions: ${extra.sorted().joinToString()}", true))
            if (candidate.scopes.isNotEmpty()) add(ApkRisk("SCOPES", "Declared scopes are metadata only: ${candidate.scopes.sorted().joinToString()}", true))
            if (candidate.targetSdk < 23) add(ApkRisk("TARGET_SDK", "Legacy Android permission model; installation may also be refused by Android.", true))
        }
    }
}

/** Private immutable-by-contract snapshot and one-shot authorization. No APK execution here. */
internal class ApkReview private constructor(
    val file: File, val bytes: StreamDigest, val identity: ApkIdentity,
    val risks: List<ApkRisk>, private val inspectedInstalled: ApkIdentity?,
    private val created: Long, private val clock: () -> Long,
) : AutoCloseable {
    internal class Approval internal constructor(internal val owner: ApkReview)
    private var issued: Approval? = null
    private var closed = false
    private var used = false
    private fun fresh() = !closed && !used && clock() >= created && clock() - created <= 600_000L
    val requiredAcknowledgements get() = risks.filter { it.acknowledgement }.map { it.code }.toSet()
    @Synchronized fun approve(codes: Set<String>): Approval {
        check(fresh() && issued == null)
        require(codes == requiredAcknowledgements) { "Every security finding must be acknowledged" }
        return Approval(this).also { issued = it }
    }
    @Synchronized fun consume(approval: Approval, installed: ApkIdentity?): File {
        check(fresh() && approval === issued && approval.owner === this) { "Approval expired or already consumed" }
        used = true
        require(installed == inspectedInstalled) { "Installed package changed; review again" }
        require(TransferPublication.safeRegular(file.parentFile!!, file) && file.length() == bytes.bytes)
        require(Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { Sha256Digest.calculateBounded(it, bytes.bytes) } == bytes) { "Reviewed APK changed" }
        return file
    }
    @Synchronized override fun close() { if (!closed) { closed = true; file.delete(); file.parentFile?.delete() } }
    companion object {
        const val MAX_APK = 104_857_600L
        private const val MAX_EXPANDED = 1_073_741_824L
        @Synchronized fun stage(root: File, input: InputStream, expected: String?, sdk: Int, expectedPackage: String?,
                  parse: (File) -> ApkIdentity, installed: (String) -> ApkIdentity?,
                  clock: () -> Long = { System.nanoTime() / 1_000_000L }): ApkReview {
            TransferPublication.prepare(root)
            require(root.canonicalFile == root.absoluteFile)
            require(root.listFiles()?.count { it.isDirectory }?.let { it < 16 } == true) { "Private review storage full" }
            val dir = File(root, UUID.randomUUID().toString()); check(dir.mkdir())
            val file = File(dir, "review.apk")
            try {
                input.use { source -> FileOutputStream(file).use { out ->
                    val buffer = ByteArray(32 * 1024); var size = 0L
                    while (true) { val n = source.read(buffer); if (n == -1) break; require(n in 1..buffer.size && n <= MAX_APK - size); out.write(buffer, 0, n); size += n }
                    require(size > 0); out.fd.sync()
                } }
                val bytes = file.inputStream().use { Sha256Digest.calculateBounded(it, MAX_APK) }
                if (expected != null) require(Sha256Digest.parse(expected) == bytes.digest) { "Published digest mismatch" }
                verifyArchive(file)
                val identity = parse(file); val prior = installed(identity.packageName)
                val risks = ApkReviewPolicy.findings(identity, prior, sdk, expectedPackage)
                check(file.setReadOnly())
                return ApkReview(file, bytes, identity, risks, prior, clock(), clock)
            } catch (e: Throwable) { file.delete(); dir.delete(); throw e }
        }
        internal fun verifyArchive(file: File) {
            ZipFile(file).use { zip ->
                val entries = zip.entries(); val names = linkedMapOf<String, Boolean>(); var total = 0L
                val buffer = ByteArray(32768)
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement(); val name = e.name.removeSuffix("/")
                    require(names.size < 20_000 && name.isNotEmpty() && name.length <= 4096 && '\\' !in name && ':' !in name && name.split('/').none { it.isEmpty() || it == "." || it == ".." } && name.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() } && names.put(name, e.isDirectory) == null) { "Unsafe APK archive entry" }
                    require(e.size >= 0 && e.size <= MAX_EXPANDED - total)
                    if (e.isDirectory) { require(e.size == 0L); continue }
                    val crc = CRC32(); var size = 0L
                    zip.getInputStream(e).use { stream -> while (true) { val n = stream.read(buffer); if (n == -1) break; require(n in 1..buffer.size && n <= e.size - size); crc.update(buffer, 0, n); size += n } }
                    require(size == e.size && crc.value == e.crc) { "APK entry integrity mismatch" }; total += size
                }
                for (name in names.keys) {
                    var parent = name.substringBeforeLast('/', ""); while (parent.isNotEmpty()) { require(names[parent] != false); parent = parent.substringBeforeLast('/', "") }
                }
                require(zip.getEntry("AndroidManifest.xml")?.let { !it.isDirectory && it.size in 1..(4 * 1024 * 1024) } == true) { "No Android manifest" }
            }
        }
    }
}
