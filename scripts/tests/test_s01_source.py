"""Offline S01 source contracts; does not build or run Android code."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]


class S01SourceContracts(unittest.TestCase):
    def test_independent_identity(self):
        build = (ROOT / "app/build.gradle.kts").read_text()
        self.assertIn('namespace = "io.github.mikeyphw.mmrl.lsposed"', build)
        self.assertIn('applicationId = "io.github.mikeyphw.mmrl.lsposed"', build)
        self.assertIn('applicationIdSuffix = ".debug"', build)
        self.assertNotIn('namespace = "com.dergoogler.mmrl"', build)

    def test_app_has_no_privileged_entrypoints(self):
        manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text()
        root = ET.fromstring(manifest)
        ns = "{http://schemas.android.com/apk/res/android}"
        permissions = [e.get(ns + "name") for e in root.findall("uses-permission")]
        self.assertEqual(permissions, ["android.permission.QUERY_ALL_PACKAGES",
                                       "android.permission.INTERNET",
                                       "android.permission.REQUEST_INSTALL_PACKAGES"])
        application = root.find("application")
        self.assertIsNotNone(application)
        self.assertEqual(len(application.findall("activity")), 1)
        self.assertEqual(len(application.findall("service")), 0)
        receivers = application.findall("receiver")
        self.assertEqual(len(receivers), 1)
        self.assertEqual(receivers[0].attrib, {ns + "name": ".ApkInstallResultReceiver", ns + "exported": "false"})
        self.assertEqual(list(receivers[0]), [])
        providers = application.findall("provider")
        self.assertEqual(len(providers), 1)
        self.assertEqual(providers[0].get(ns + "exported"), "false")
        self.assertEqual(providers[0].get(ns + "grantUriPermissions"), "true")
        self.assertEqual(providers[0].get(ns + "name"), "androidx.core.content.FileProvider")

    def test_package_visibility_scope_is_documented(self):
        manifest_path = ROOT / "app/src/main/AndroidManifest.xml"
        source = manifest_path.read_text()
        root = ET.fromstring(source)
        ns = "{http://schemas.android.com/apk/res/android}"
        tools_ns = "{http://schemas.android.com/tools}"
        permissions = root.findall("uses-permission")
        self.assertEqual(len(permissions), 3)
        self.assertEqual([p.get(ns + "name") for p in permissions],
                         ["android.permission.QUERY_ALL_PACKAGES", "android.permission.INTERNET", "android.permission.REQUEST_INSTALL_PACKAGES"])
        self.assertEqual(permissions[0].get(tools_ns + "ignore"),
                         "QueryAllPackagesPermission")
        self.assertIn("arbitrary", source)
        self.assertIn("reassessed for any Play distribution", source)
        scanner = (ROOT / "app/src/main/java/io/github/mikeyphw/mmrl/lsposed/ModuleDiscovery.kt").read_text()
        self.assertIn("getInstalledApplications", scanner)
        self.assertIn("PackageManager.GET_META_DATA", scanner)

    def test_no_cli_or_root_transport(self):
        source = "\n".join(p.read_text() for p in (ROOT / "app/src/main/java").rglob("*.kt"))
        main = (ROOT / "app/src/main/java/io/github/mikeyphw/mmrl/lsposed/MainActivity.kt").read_text()
        self.assertNotIn("ProcessBuilder(", main)
        self.assertNotIn("RootService.bind", main)
        self.assertEqual(source.count('"scope add" ->'), 1)
        self.assertEqual(source.count('"modules enable" ->'), 1)
        self.assertNotIn('"scope set" ->', source)
        self.assertNotIn('"db reset" ->', source)
        self.assertIn("ZipFile", source)
        self.assertIn("getInstalledApplications", source)

    def test_hosted_devtool_only(self):
        flow = (ROOT / ".github/workflows/s01-hosted-devtool.yml").read_text()
        self.assertIn('scripts/hosted_devtool.py run --node apk', flow)
        self.assertIn('scripts/hosted_devtool.py run --node lint', flow)
        # Devtool owns APK, lint and JVM tasks. Its reviewed provider does not
        # support :app:assembleDebugAndroidTest, so allow exactly one hosted
        # standalone instrumentation/lab build group and reject any other direct Gradle.
        direct = re.findall(r'(?m)^\s+(?:gradle|\./gradlew)\s.*$', flow)
        self.assertEqual([x.strip() for x in direct], [
            './gradlew --no-daemon :app:assembleDebugAndroidTest :hook-lab-module:assembleDebug :hook-lab-target:assembleDebug'
        ])
        config = (ROOT / ".devtool.toml").read_text()
        self.assertIn('[targets.lsposed_app.workflows]', config)
        self.assertIn('ci_android_wrapper_jar_sha256 = "d3b261c2820e9e3d8d639ed084900f11f4a86050a8f83342ade7b6bc9b0d2bdd"', config)
        self.assertIn('gradle_tasks = [":app:assembleDebug"]', config)
        self.assertIn('gradle_tasks = [":app:lintDebug"]', config)

    def test_english_only_resources_and_symbols_exist(self):
        resource_root = ROOT / "app/src/main/res"
        en = ET.parse(resource_root / "values/strings.xml").getroot()
        translations = sorted(resource_root.glob("values-*/strings.xml"))
        self.assertEqual(translations, [],
                         "S11 main is English-only; do not require historical removed translations")
        src = (ROOT / "app/src/main/java/io/github/mikeyphw/mmrl/lsposed/MainActivity.kt").read_text()
        symbols = set(re.findall(r"R\.string\.([A-Za-z][A-Za-z0-9_]*)", src))
        defined = {e.get("name") for e in en}
        self.assertFalse(symbols - defined, symbols - defined)

    def test_android_resource_ascii_apostrophes_are_escaped(self):
        # XML parsers permit raw ASCII apostrophes, but Android AAPT does not
        # accept them inside ordinary <string> resource bodies.
        resource = ET.parse(ROOT / "app/src/main/res/values/strings.xml").getroot()
        for item in resource.findall("string"):
            value = "".join(item.itertext())
            if value.startswith('"') and value.endswith('"'):
                continue
            with self.subTest(resource=item.get("name")):
                self.assertFalse(self._has_raw_apostrophe(value),
                                 f"Unescaped apostrophe in {item.get('name')}")

    @staticmethod
    def _has_raw_apostrophe(value: str) -> bool:
        for index, char in enumerate(value):
            if char != "'":
                continue
            n = 0
            at = index - 1
            while at >= 0 and value[at] == "\\":
                n += 1
                at -= 1
            if n % 2 == 0:
                return True
        return False

    def test_apostrophe_detector_examples(self):
        self.assertTrue(self._has_raw_apostrophe("Vector's"))
        self.assertFalse(self._has_raw_apostrophe("Vector\\'s"))
        self.assertTrue(self._has_raw_apostrophe("Vector\\\\'s"))

    def test_drawable_references_exist(self):
        src = (ROOT / "app/src/main/java/io/github/mikeyphw/mmrl/lsposed/MainActivity.kt").read_text()
        for symbol in set(re.findall(r"R\.drawable\.([A-Za-z][A-Za-z0-9_]*)", src)):
            self.assertTrue((ROOT / "app/src/main/res/drawable" / (symbol + ".xml")).is_file())
        for f in (ROOT / "app/src/main/res/drawable").glob("*.xml"):
            ET.parse(f)

    def test_android_code_does_not_claim_hooks(self):
        src = (ROOT / "app/src/main/java/io/github/mikeyphw/mmrl/lsposed/MainActivity.kt").read_text()
        self.assertIn("Live hooks are not verified", src)
        self.assertIn("ScopeDraftPage", src)
        self.assertNotIn("scope set", src)


if __name__ == "__main__":
    unittest.main()
