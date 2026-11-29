package io.github.mikeyphw.mmrl.lsposed

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real Android archive parser against the signed target APK; never creates an installer session. */
@RunWith(AndroidJUnit4::class)
class M4CApkReviewInstrumentedTest {
    @Test fun realTargetArchiveIdentity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(context.cacheDir, "m4c-parser-${UUID.randomUUID()}")
        try {
            val apk = File(context.applicationInfo.sourceDir)
            ApkReview.stage(sandbox, apk.inputStream(), null, android.os.Build.VERSION.SDK_INT, context.packageName,
                { AndroidApkInspector.parse(context, it) }, { AndroidApkInspector.installed(context, it) }).use { review ->
                val installed = requireNotNull(AndroidApkInspector.installed(context, context.packageName))
                assertEquals(context.packageName, review.identity.packageName)
                assertEquals(installed.signers, review.identity.signers)
                assertEquals(installed.versionCode, review.identity.versionCode)
                assertTrue(review.requiredAcknowledgements.contains("PUBLISHER"))
            }
        } finally { sandbox.deleteRecursively() }
    }
    @Test fun digestMismatchAndMalformedArchiveRefused() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(context.cacheDir, "m4c-negative-${UUID.randomUUID()}")
        try {
            val apk = File(context.applicationInfo.sourceDir)
            val bad = runCatching { ApkReview.stage(sandbox, apk.inputStream(), "0".repeat(64), android.os.Build.VERSION.SDK_INT, context.packageName,
                { AndroidApkInspector.parse(context, it) }, { AndroidApkInspector.installed(context, it) }).close() }
            assertTrue(bad.isFailure)
            val truncated = runCatching { ApkReview.stage(sandbox, byteArrayOf(80,75,3,4).inputStream(), null, android.os.Build.VERSION.SDK_INT, null,
                { AndroidApkInspector.parse(context, it) }, { AndroidApkInspector.installed(context, it) }).close() }
            assertTrue(truncated.isFailure)
            assertTrue(sandbox.listFiles().orEmpty().isEmpty())
        } finally { sandbox.deleteRecursively() }
    }
}
