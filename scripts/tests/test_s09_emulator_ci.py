"""S09 non-root hosted emulator UI gate: fail-closed source and host contracts."""
from __future__ import annotations
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch

ROOT=Path(__file__).resolve().parents[2]
SPEC=importlib.util.spec_from_file_location('ci_emulator',ROOT/'scripts/ci_emulator.py')
ci=importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(ci)

class EmulatorGateContracts(unittest.TestCase):
    def test_ci_has_pinned_action_and_blocking_job(self):
        flow=(ROOT/'.github/workflows/s01-hosted-devtool.yml').read_text()
        self.assertIn('emulator-instrumentation:',flow)
        self.assertIn('needs: hosted-debug',flow)
        self.assertIn('needs: [hosted-debug, emulator-instrumentation]',flow)
        self.assertIn('ReactiveCircus/android-emulator-runner@a421e43855164a8197daf9d8d40fe71c6996bb0d',flow)
        self.assertIn('api-level: 36',flow)
        self.assertIn('run --out',flow)
        self.assertIn('Build Android instrumentation + isolated Vector hook lab (hosted only)',flow)
        self.assertIn('mmrl-lsposed-pr-emulator-',flow)
        self.assertIn('mmrl-lsposed-emulator-api36-',flow)

    def test_emulator_class_cannot_trigger_s08_privileged_test(self):
        src=(ROOT/'app/src/androidTest/java/io/github/mikeyphw/mmrl/lsposed/S09EmulatorUiTest.kt').read_text()
        self.assertEqual(src.count('@Test fun '),4)
        self.assertIn('VectorUiSession::class.java',src)
        self.assertIn('Root connection must be explicit',src)
        self.assertIn('LocalSettings.isEmulator()', (ROOT/'app/src/main/java/io/github/mikeyphw/mmrl/lsposed/MainActivity.kt').read_text())
        self.assertIn('createAndroidComposeRule<MainActivity>()',src)
        self.assertIn('performTextInput("ci-test-absent-module")',src)
        for s in ('VectorMutation.change(', 'VectorReadOnly.inspect(',
                  'RootService.bind(', 'adb shell', 'scope add', 'modules enable',
                  'S08LabWriteDeviceTest(', 'S08ReadOnlyDeviceTest('):
            self.assertNotIn(s,src)
        self.assertEqual(ci.CLASS,'io.github.mikeyphw.mmrl.lsposed.S09EmulatorUiTest')

    def test_compose_semantics_node_assertions_are_members_not_imports(self):
        # CI 41758649327: assertExists/assertDoesNotExist are member methods of
        # SemanticsNodeInteraction; they are not importable top-level extensions.
        src=(ROOT/'app/src/androidTest/java/io/github/mikeyphw/mmrl/lsposed/S09EmulatorUiTest.kt').read_text()
        for symbol in ('assertExists', 'assertDoesNotExist'):
            with self.subTest(symbol=symbol):
                self.assertNotIn(f'import androidx.compose.ui.test.{symbol}',src)
                self.assertIn(f'.{symbol}()',src)
        # assertTextContains is a real Compose UI test extension and must stay imported.
        self.assertIn('import androidx.compose.ui.test.assertTextContains',src)
        self.assertIn('.assertTextContains("ci-test-absent-module")',src)

    def test_ui_test_has_stable_navigation_tags(self):
        src=(ROOT/'app/src/main/java/io/github/mikeyphw/mmrl/lsposed/MainActivity.kt').read_text()
        self.assertIn('Modifier.testTag("nav_${destination.name.lowercase()}")',src)
        self.assertIn('Modifier.testTag("vector_connect")',src)
        self.assertIn('Modifier.fillMaxWidth().testTag("module_search")',src)
        self.assertIn('Modifier.testTag("open_settings")',src)

    def test_runner_rejects_false_junit_success(self):
        true='Time: 12.0\n\nOK (4 tests)\n'
        self.assertTrue(ci.junit_passed(0,true,''))
        self.assertTrue(ci.junit_passed(0,true+'INSTRUMENTATION_CODE: -1\n',''))
        for rc,stdout,stderr in ((1,true,''),(0,'OK (1 test)\n',''),
            (0,'OK (3 tests)\n',''),(0,'INSTRUMENTATION_CODE: -1\n',''),
            (0,true+'INSTRUMENTATION_CODE: 0\n',''),
            (0,true+'FAILURES!!!\n',''),
            (0,true,'INSTRUMENTATION_FAILED')):
            with self.subTest(rc=rc,stdout=stdout,stderr=stderr):
                self.assertFalse(ci.junit_passed(rc,stdout,stderr))

    def test_activity_classes_have_exact_counts_and_nonroot_scope(self):
        self.assertEqual(len(ci.NON_ROOT_TESTS), 6)
        self.assertEqual(sum(n for _, n in ci.NON_ROOT_TESTS), 10)
        self.assertEqual(ci.NON_ROOT_TESTS[0], (ci.CLASS, 4))
        for name, count in ci.NON_ROOT_TESTS:
            path=ROOT/'app/src/androidTest/java'/Path(*name.split('.')).with_suffix('.kt')
            source=path.read_text()
            self.assertEqual(source.count('@Test fun '), count)
            for term in ('VectorMutation.change(', 'RootService.bind(', 'S08LabWriteDeviceTest('):
                self.assertNotIn(term, source)
        self.assertTrue(ci.junit_passed(0, 'OK (1 test)\n', '', 1))
        self.assertFalse(ci.junit_passed(0, 'OK (4 tests)\n', '', 1))
        self.assertFalse(ci.junit_passed(0, 'OK (1 test)\nOK (1 test)\n', '', 1))

    def test_room_migration_instrumentation_uses_explicit_database_lifecycle(self):
        # S01 run 46031858111: RoomDatabase is not a Closeable receiver.
        # Retain both actual migration/reopen assertions and close before deletion.
        src=(ROOT/'app/src/androidTest/java/io/github/mikeyphw/mmrl/lsposed/M1CActivityPersistenceInstrumentedTest.kt').read_text()
        self.assertNotRegex(src, r'\.build\(\)\s*\.use\b')
        self.assertRegex(src, r'finally\s*\{\s*db\.close\(\)\s*\}')
        self.assertRegex(src, r'finally\s*\{\s*reopened\.close\(\)\s*\}')
        self.assertEqual(src.count('.addMigrations(ActivityHistoryMigration1To2).build()'),2)
        self.assertIn('SQLiteDatabase.openOrCreateDatabase(file, null).use',src)
        self.assertIn('db.version = 1',src)
        self.assertIn('db.entries().saveHistory(',src)
        self.assertIn('reopened.entries().page(limit = 50, offset = 0)',src)
        self.assertLess(src.index('db.close()'),src.index('val reopened ='))
        self.assertLess(src.index('reopened.close()'),src.index('context.deleteDatabase(name)'))

    def test_activity_receipts_preserve_supplied_storage_context(self):
        # S01 run 46036580655: instrumentation Context.applicationContext
        # is null. Do not redirect package-private preferences or files.
        root = ROOT / 'app/src/main/java/io/github/mikeyphw/mmrl/lsposed'
        journal = (root / 'ActivityTransferJournal.kt').read_text()
        capture = (root / 'ActivityReceiptCapture.kt').read_text()
        self.assertNotIn('context.applicationContext', journal)
        self.assertNotIn('context.applicationContext', capture)
        self.assertIn('context.getSharedPreferences(FILE, Context.MODE_PRIVATE)', journal)
        self.assertEqual(capture.count('ActivityReceiptArchive.append(context.filesDir, receipt)'), 2)
        self.assertIn('ActivityReceiptArchive.read(context.filesDir)', capture)
        test = (ROOT / 'app/src/androidTest/java/io/github/mikeyphw/mmrl/lsposed/M1CTransferAttemptHistoryInstrumentedTest.kt').read_text()
        self.assertIn('InstrumentationRegistry.getInstrumentation().targetContext', test)
        self.assertNotIn('InstrumentationRegistry.getInstrumentation().context', test)
        self.assertIn('assertEquals(target.applicationInfo.uid, Process.myUid())', test)
        self.assertIn('val nonce = UUID.randomUUID().toString()', test)
        self.assertIn('val name = "m1c-transfer-test-$nonce"', test)
        self.assertIn('val directory = File(target.cacheDir, name)', test)
        self.assertIn('object : ContextWrapper(target)', test)
        self.assertIn('override fun getApplicationContext(): Context = this', test)
        self.assertIn('override fun getFilesDir(): File = directory', test)
        self.assertIn('return target.getSharedPreferences(name, mode)', test)
        self.assertIn('prefs.edit().putString("probe", nonce).commit()', test)
        self.assertIn('assertTrue(prefs.edit().clear().commit())', test)
        self.assertIn('assertTrue(target.deleteSharedPreferences(name))', test)
        self.assertIn('assertTrue(directory.deleteRecursively())', test)
        self.assertIn('!prefs(context).edit().putString(KEY, encoded).commit()', journal)
        self.assertNotIn('target.getSharedPreferences("activity_transfer_ledger_v1"', test)
        self.assertIn('assertTrue(archive.isFile)', test)
        self.assertIn('prefs.getString("entries", "[]")!!.contains(first)', test)
        self.assertIn('prefs.getString("entries", "[]")!!.contains(second)', test)
        self.assertIn('assertEquals("TRANSFER_FAILED", failed.failure)', test)
        self.assertIn('assertEquals(100, successful.percent)', test)

    def test_all_allowlisted_classes_are_executed_and_any_failure_blocks(self):
        identity={'source_sha':'a'*40,'run_id':1,'attempt':1,'event':'pull_request',
                  'app_sha256':'b'*64,'test_sha256':'c'*64}
        for fail in (False, True):
            with tempfile.TemporaryDirectory() as td:
                calls=[]
                def execute(args, **kwargs):
                    name=args[args.index('class')+1]
                    calls.append(name)
                    count=dict(ci.NON_ROOT_TESTS)[name]
                    output=f'OK ({count} {"test" if count == 1 else "tests"})\n'
                    if fail and name==ci.NON_ROOT_TESTS[-1][0]: output='OK (0 tests)\n'
                    return SimpleNamespace(returncode=0,stdout=output,stderr='')
                def checked(*args, **kwargs):
                    if args==('adb','devices'): return SimpleNamespace(stdout='List of devices attached\nemulator-5554\tdevice\n')
                    if 'getprop' in args: return SimpleNamespace(stdout='36\n')
                    return SimpleNamespace(stdout='Success\n')
                with (patch.object(ci,'validated_pair',return_value=(Path('a.apk'),Path('b.apk'),identity)),
                      patch.object(ci,'run_checked',side_effect=checked),
                      patch.object(ci.subprocess,'run',side_effect=execute)):
                    if fail:
                        with self.assertRaisesRegex(ValueError,'did not pass'): ci.run_emulator(Path(td))
                    else: ci.run_emulator(Path(td))
                self.assertEqual(calls,[name for name,_ in ci.NON_ROOT_TESTS])
                report=json.loads((Path(td)/'emulator-report.json').read_text())
                self.assertEqual(report['expected_test_count'],10)
                self.assertEqual(report['status'],'FAIL_EMULATOR_UI' if fail else 'PASS_NON_ROOT_UI')

    def test_source_identity_required_and_no_secret_pr(self):
        good={'GITHUB_REPOSITORY':ci.REPO,'GITHUB_ACTIONS':'true','GITHUB_SHA':'a'*40,
              'GITHUB_RUN_ID':'1234','GITHUB_RUN_ATTEMPT':'1','GITHUB_EVENT_NAME':'pull_request'}
        with patch.dict('os.environ',good,clear=True):
            self.assertEqual(ci.expected_host(),('a'*40,1234,1,'pull_request'))
        for key in ('GITHUB_REPOSITORY','GITHUB_RUN_ID','GITHUB_SHA'):
            with patch.dict('os.environ',{k:v for k,v in good.items() if k!=key},clear=True):
                with self.assertRaises(ValueError):ci.expected_host()

    def test_pr_stage_only_pr_and_exact_files(self):
        with tempfile.TemporaryDirectory() as td:
            path=Path(td)/'not-a-real-apk.apk';path.write_bytes(b'0'*2048)
            self.assertEqual(ci.checked_file(path),path)
            path.rename(Path(td)/'different.txt')
            with self.assertRaises(ValueError):ci.checked_file(Path(td)/'different.txt')

    def test_verifier_does_not_invoke_root_or_vector(self):
        src=(ROOT/'scripts/ci_emulator.py').read_text()
        self.assertIn("'shell','am','instrument','-w','-e','class',test_class",src)
        self.assertIn("'root_required':False",src)
        self.assertIn("'s08_physical_tests_executed':False",src)
        self.assertIn("'vector_writes_attempted':0",src)
        for prohibited in ('--authorize-lab-changes','scope add','modules enable',
                           'scripts/s08_device_lab.py','S08LabWriteDeviceTest'):
            self.assertNotIn(prohibited,src)

    def test_pr_packaging_checks_manifest_signer_and_target(self):
        import hashlib
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            app=root/'app-debug.apk';app.write_bytes(b'A'*4096)
            test=root/'app-debug-androidTest.apk';test.write_bytes(b'B'*4096)
            pair=root/'stage'
            def checked(path):return app if str(path).endswith('/debug/app-debug.apk') else test
            with patch.object(ci,'expected_host',return_value=('a'*40,10,1,'pull_request')), \
                 patch.object(ci,'checked_file',side_effect=checked), \
                 patch.object(ci,'package_badging',side_effect=[
                    (ci.PACKAGE,None,None),(ci.TEST_PACKAGE,ci.PACKAGE,ci.RUNNER)]), \
                 patch.object(ci,'signing_certificate',side_effect=['b'*64,'b'*64]):
                ci.stage_pr(pair)
            doc=json.loads((pair/'pr-receipt.json').read_text())
            self.assertEqual(doc['certificate_sha256'],'b'*64)
            self.assertEqual(doc['app_package'],ci.PACKAGE)
            self.assertEqual(doc['instrumentation_target'],ci.PACKAGE)
            self.assertEqual(doc['test']['size'],4096)

    def test_pr_packaging_refuses_wrong_target_or_mismatched_signer(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);app=root/'app-debug.apk';app.write_bytes(b'A'*4096)
            test=root/'app-debug-androidTest.apk';test.write_bytes(b'B'*4096)
            def checked(path):return app if str(path).endswith('/debug/app-debug.apk') else test
            with patch.object(ci,'expected_host',return_value=('a'*40,10,1,'pull_request')), \
                 patch.object(ci,'checked_file',side_effect=checked), \
                 patch.object(ci,'package_badging',side_effect=[
                    (ci.PACKAGE,None,None),(ci.TEST_PACKAGE,'foreign.target',ci.RUNNER)]):
                with self.assertRaisesRegex(ValueError,'package/runner'):
                    ci.stage_pr(root/'stage1')
            with patch.object(ci,'expected_host',return_value=('a'*40,10,1,'pull_request')), \
                 patch.object(ci,'checked_file',side_effect=checked), \
                 patch.object(ci,'package_badging',side_effect=[
                    (ci.PACKAGE,None,None),(ci.TEST_PACKAGE,ci.PACKAGE,ci.RUNNER)]), \
                 patch.object(ci,'signing_certificate',side_effect=['a'*64,'b'*64]):
                with self.assertRaisesRegex(ValueError,'signer differs'):
                    ci.stage_pr(root/'stage2')

    def test_pr_badging_allows_intervening_label_and_attribute_order(self):
        # AGP/AAPT may add label or other attributes between runner and target.
        cases = (
            "instrumentation: name='androidx.test.runner.AndroidJUnitRunner' "
            "label='Instrumentation tests' "
            "targetPackage='io.github.mikeyphw.mmrl.lsposed.debug'",
            "instrumentation: targetPackage='io.github.mikeyphw.mmrl.lsposed.debug' "
            "functionalTest='0' name='androidx.test.runner.AndroidJUnitRunner' "
            "label=''",
        )
        for line in cases:
            with self.subTest(line=line), \
                 patch.object(ci,'host_android_tool',return_value=Path('/mock/aapt')), \
                 patch.object(ci,'run_checked',return_value=SimpleNamespace(stdout=(
                     f"package: name='{ci.TEST_PACKAGE}' versionCode='1'\n{line}\n"))):
                self.assertEqual(ci.package_badging(Path('test.apk')),
                                 (ci.TEST_PACKAGE, ci.PACKAGE, ci.RUNNER))

    def test_pr_badging_refuses_missing_duplicate_and_incomplete_entries(self):
        invalid = (
            "instrumentation: name='androidx.test.runner.AndroidJUnitRunner' label=''",
            "instrumentation: name='androidx.test.runner.AndroidJUnitRunner' "
            "name='other.runner' targetPackage='io.github.mikeyphw.mmrl.lsposed.debug'",
            "instrumentation: name='androidx.test.runner.AndroidJUnitRunner' "
            "targetPackage='io.github.mikeyphw.mmrl.lsposed.debug'\n"
            "instrumentation: name='another.runner' targetPackage='other.pkg'",
        )
        for line in invalid:
            with self.subTest(line=line), \
                 patch.object(ci,'host_android_tool',return_value=Path('/mock/aapt')), \
                 patch.object(ci,'run_checked',return_value=SimpleNamespace(stdout=(
                     f"package: name='{ci.TEST_PACKAGE}' versionCode='1'\n{line}\n"))):
                with self.assertRaisesRegex(ValueError,'instrumentation'):
                    ci.package_badging(Path('test.apk'))


    def test_xmltree_fallback_extracts_real_instrumentation(self):
        xmltree=("N: android=http://schemas.android.com/apk/res/android\n"
                 "  E: manifest (line=2)\n"
                 "    A: package=\"io.github.mikeyphw.mmrl.lsposed.debug.test\"\n"
                 "    E: instrumentation (line=9)\n"
                 "      A: android:label(0x01010001)=\"Tests\" (Raw: \"Tests\")\n"
                 "      A: android:name(0x01010003)=\"androidx.test.runner.AndroidJUnitRunner\"\n"
                 "      A: android:targetPackage(0x01010021)=\"io.github.mikeyphw.mmrl.lsposed.debug\"\n")
        badging=f"package: name='{ci.TEST_PACKAGE}' versionCode='1'\n"
        with patch.object(ci,'host_android_tool',return_value=Path('/mock/aapt')), \
             patch.object(ci,'run_checked',side_effect=[
                 SimpleNamespace(stdout=badging),SimpleNamespace(stdout=xmltree)]):
            self.assertEqual(ci.package_badging(Path('test.apk')),
                             (ci.TEST_PACKAGE,ci.PACKAGE,ci.RUNNER))

    def test_xmltree_fallback_absent_instrumentation_is_not_invented(self):
        sample=("E: manifest (line=1)\n"
                "  A: package=\"io.github.mikeyphw.mmrl.lsposed.debug\"\n"
                "  E: application (line=4)\n")
        self.assertEqual(ci.parse_xmltree_instrumentation(sample),(None,None))
        badging=f"package: name='{ci.PACKAGE}' versionCode='1'\n"
        with patch.object(ci,'host_android_tool',return_value=Path('/mock/aapt')), \
             patch.object(ci,'run_checked',side_effect=[
                 SimpleNamespace(stdout=badging),SimpleNamespace(stdout=sample)]):
            self.assertEqual(ci.package_badging(Path('app.apk')),(ci.PACKAGE,None,None))

    def test_xmltree_fallback_refuses_incomplete_ambiguous_or_forged(self):
        base="  E: manifest (line=1)\n    E: instrumentation (line=3)\n"
        good=("      A: android:name(0x01010003)=\"androidx.test.runner.AndroidJUnitRunner\"\n"
              "      A: android:targetPackage(0x01010021)=\"io.github.mikeyphw.mmrl.lsposed.debug\"\n")
        cases=(base+"      A: android:name(0x01010003)=\"runner\"\n",
               base+good+"    E: instrumentation (line=12)\n"+good,
               base+good+"      A: android:name(0x01010003)=\"other.runner\"\n",
               base+good.replace('targetPackage(0x01010021)','targetPackage(0x01010003)'),
               base+good.replace('AndroidJUnitRunner',''))
        for tree in cases:
            with self.subTest(tree=tree):
                with self.assertRaises(ValueError):
                    ci.parse_xmltree_instrumentation(tree)

    def test_xmltree_fallback_only_accepts_exact_allowlisted_identity(self):
        good=("  E: manifest (line=1)\n"
              "    E: instrumentation (line=3)\n"
              "      A: android:name(0x01010003)=\"androidx.test.runner.AndroidJUnitRunner\"\n"
              "      A: android:targetPackage(0x01010021)=\"io.github.mikeyphw.mmrl.lsposed.debug\"\n")
        self.assertEqual(ci.parse_xmltree_instrumentation(good),
                         (ci.PACKAGE, ci.RUNNER))
        for invalid in (
            good.replace('AndroidJUnitRunner', ''),
            good.replace('AndroidJUnitRunner', 'AndroidJUnitRunnerExtra'),
            good.replace('androidx.test.runner.', 'androidx.test.unknown.'),
            good.replace('io.github.mikeyphw.mmrl.lsposed.debug',
                         'io.github.mikeyphw.mmrl.lsposed'),
            good.replace('io.github.mikeyphw.mmrl.lsposed.debug',
                         'io.github.mikeyphw.mmrl.lsposed.debug.evil'),
        ):
            with self.subTest(invalid=invalid):
                with self.assertRaisesRegex(ValueError, 'Unexpected instrumentation'):
                    ci.parse_xmltree_instrumentation(invalid)

    def test_manifest_package_and_signer_extraction(self):
        sample=("package: name='io.github.mikeyphw.mmrl.lsposed.debug.test' versionCode='1'\n"
                "instrumentation: name='androidx.test.runner.AndroidJUnitRunner' "
                "targetPackage='io.github.mikeyphw.mmrl.lsposed.debug'\n")
        with patch.object(ci,'host_android_tool',return_value=Path('/mock/aapt')), \
             patch.object(ci,'run_checked',return_value=SimpleNamespace(stdout=sample)):
            self.assertEqual(ci.package_badging(Path('test.apk')),
                (ci.TEST_PACKAGE,ci.PACKAGE,ci.RUNNER))
        with patch.object(ci,'host_android_tool',return_value=Path('/mock/apksigner')), \
             patch.object(ci,'run_checked',return_value=SimpleNamespace(stdout=(
                 'Signer #1 certificate SHA-256 digest: '+'c'*64+'\n'))):
            self.assertEqual(ci.signing_certificate(Path('test.apk')),'c'*64)

if __name__=='__main__':unittest.main()
