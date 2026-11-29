"""M4-C/M5-C production entry-point security and recovery contracts."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[2]
SRC=ROOT/'app/src/main/java/io/github/mikeyphw/mmrl/lsposed'

def text(name): return (SRC/name).read_text()

class ApkReviewIntegration(unittest.TestCase):
    def test_callback_private_and_install_permission_explicit(self):
        root=ET.parse(ROOT/'app/src/main/AndroidManifest.xml').getroot()
        a='{http://schemas.android.com/apk/res/android}'
        receivers=root.findall('application/receiver')
        matches=[r for r in receivers if r.get(a+'name')=='.ApkInstallResultReceiver']
        self.assertEqual(len(matches),1);self.assertEqual(matches[0].get(a+'exported'),'false')
        self.assertEqual(sum(p.get(a+'name')=='android.permission.REQUEST_INSTALL_PACKAGES' for p in root.findall('uses-permission')),1)
    def test_exact_approval_before_installer_commit(self):
        handoff=text('ApkInstallHandoff.kt'); ui=text('ApkReviewUi.kt')
        self.assertLess(handoff.index('review.consume('),handoff.index('installer.createSession('))
        self.assertLess(handoff.index('log.update(receipt.id, ApkInstallState.COMMIT_INTENT)'),handoff.index('session.commit('))
        self.assertIn('USER_ACTION_REQUIRED',handoff);self.assertIn('canRequestPackageInstalls()',handoff)
        self.assertIn('acknowledged == review.requiredAcknowledgements',ui)
    def test_private_archive_and_no_automatic_scope_changes(self):
        for name in ('ApkReviewPolicy.kt','ApkBatchJournal.kt','ApkInstallHandoff.kt','ApkReviewUi.kt'):
            src=text(name)
            for bad in ('VectorMutation.change(', 'RootService.bind(', 'Runtime.getRuntime().exec(', 'INSTALL_PACKAGES"'):
                self.assertNotIn(bad,src)
        handoff=text('ApkInstallHandoff.kt'); self.assertIn('apk-private-review',handoff);self.assertIn('row.signerHashes',handoff)
    def test_ui_entry_points_and_readonly_activity(self):
        src=text('EcosystemPages.kt'); activity=text('ActivityPage.kt')
        for marker in ('ApkInstallHandoff.reviewSaved(', 'ApkInstallHandoff.stage(', 'ApkBatchActions.plan(', 'ApkBatchActions.queue(', 'ApkBatchActions.review(', 'ApkBatchActions.cancel(', 'ApkInstallHandoff.submit('):
            self.assertIn(marker,src)
        for marker in ('APK batch history · read-only','Android installer history · read-only'):
            self.assertIn(marker,activity)
        for marker in ('ApkInstallHandoff.submit(', 'ApkBatchActions.queue(', 'ApkBatchActions.cancel(', 'VectorMutation.change('): self.assertNotIn(marker,activity)
    def test_protected_transfer_and_unknown_install_reconciliation(self):
        self.assertIn('beforeRemove',text('DurableTransferQueue.kt'));self.assertIn('beforeRemove',text('AppTransferQueue.kt'))
        handoff=text('ApkInstallHandoff.kt')
        self.assertIn('ApkInstallState.UNKNOWN',handoff);self.assertIn('ApkInstallState.RECONCILED',handoff);self.assertIn('mySessions',handoff)
        self.assertIn('fun cancelPending(',handoff);self.assertIn('session.appPackageName == row.packageName',handoff);self.assertLess(handoff.index('log.update(id, ApkInstallState.UNKNOWN)'),handoff.index('installer.abandonSession(row.sessionId)'));self.assertIn('ApkInstallHandoff.cancelPending(',text('EcosystemPages.kt'));self.assertIn('STATUS_SUCCESS',handoff);self.assertIn('installed.signers == row.signerHashes',handoff)
    def test_hosted_real_parser_keeps_all_previous_tests(self):
        runner=(ROOT/'scripts/ci_emulator.py').read_text()
        self.assertIn('M4CApkReviewInstrumentedTest", 2)',runner)
        for n in ('S09EmulatorUiTest','M1CActivityHistoryPaginationInstrumentedTest','M1CActivityPersistenceInstrumentedTest','M1CReceiptArchiveInstrumentedTest','M1CTransferAttemptHistoryInstrumentedTest'): self.assertIn(n,runner)
        src=(ROOT/'app/src/androidTest/java/io/github/mikeyphw/mmrl/lsposed/M4CApkReviewInstrumentedTest.kt').read_text()
        self.assertEqual(src.count('@Test fun '),2);self.assertIn('AndroidApkInspector.parse',src);self.assertNotIn('session.commit(',src)

if __name__=='__main__': unittest.main()
