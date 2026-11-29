package io.github.mikeyphw.mmrl.lsposed

import org.junit.Test

class ApkReviewBatchTest {
    @Test fun archiveAndDigest() = ApkReviewBatchCases.archiveAndDigest()
    @Test fun signerAndIdentity() = ApkReviewBatchCases.signerAndIdentity()
    @Test fun approvalOwnershipExpiryAndTampering() = ApkReviewBatchCases.approvalOwnershipExpiryAndTampering()
    @Test fun batchFailureIsolation() = ApkReviewBatchCases.batchFailureIsolation()
    @Test fun durableInstallAndNoUnknownRetry() = ApkReviewBatchCases.durableInstallAndNoUnknownRetry()
    @Test fun duplicatePackageAndKnownRetry() = ApkReviewBatchCases.duplicatePackageAndKnownRetry()
}
