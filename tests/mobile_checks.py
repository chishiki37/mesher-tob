"""Cross-platform configuration and source invariants. Run from the repository root."""
from pathlib import Path
import plistlib
import unittest
from xml.etree import ElementTree as ET

app = Path("android/app/src/main")
android = app / "java/app/hermes/android"
ios = Path("ios/Hermes")


class MobileChecks(unittest.TestCase):
    def test_backup_exclusions(self):
        manifest = ET.parse(app / "AndroidManifest.xml").find("application")
        ns = "{http://schemas.android.com/apk/res/android}"
        self.assertEqual(manifest.get(ns + "allowBackup"), "false")
        self.assertEqual(manifest.get(ns + "dataExtractionRules"), "@xml/data_extraction_rules")
        config = ET.parse(app / "res/xml/data_extraction_rules.xml")
        for mode in ("cloud-backup", "device-transfer"):
            domains = {x.get("domain") for x in config.findall(mode + "/exclude") if x.get("path") == "."}
            self.assertTrue({"file", "sharedpref"} <= domains)

    def test_no_payload_diagnostics(self):
        for root, extension in [(ios, "*.swift"), (android, "*.kt")]:
            for path in root.rglob(extension):
                self.assertNotRegex(path.read_text(), r"Log\.(brief|rpc|chat)\(", str(path))

    def test_credential_storage(self):
        self.assertNotIn('getSharedPreferences("hermes.tokens.fallback"', (android / "core/ServerSettings.kt").read_text())
        self.assertIn("kSecAttrAccessibleWhenUnlockedThisDeviceOnly", (ios / "App/ServerSettings.swift").read_text())

    def test_release_settings(self):
        gradle = Path("android/app/build.gradle.kts").read_text()
        self.assertNotIn('signingConfigs.getByName("debug")', gradle)
        self.assertIn("isMinifyEnabled = true", gradle)
        info = plistlib.loads((ios / "Info.plist").read_bytes())
        self.assertEqual(info["CFBundleShortVersionString"], "$(MARKETING_VERSION)")

    def test_shared_browser_runtime(self):
        swift = (ios / "Views/BrowserAgent.swift").read_text()
        js = swift.split('static let core = #"""\n')[1].split('"""#')[0]
        self.assertEqual(js, (app / "assets/browser.js").read_text())
        self.assertIn("if (isSecret(f))", js)
        self.assertNotIn("addJavascriptInterface", (android / "ui/ChatBrowser.kt").read_text())

    def test_build_numbers(self):
        import re
        project = Path("ios/Hermes.xcodeproj/project.pbxproj").read_text()
        gradle = Path("android/app/build.gradle.kts").read_text()
        versions = set(re.findall(r"CURRENT_PROJECT_VERSION = (\d+);", project))
        self.assertEqual(versions, {re.search(r"versionCode = .*\?: (\d+)", gradle).group(1)})
        self.assertEqual(set(re.findall(r"MARKETING_VERSION = ([\d.]+);", project)),
                         {re.search(r'versionName = "([^"]+)"', gradle).group(1)})

    def test_ios_sources_in_target(self):
        project = Path("ios/Hermes.xcodeproj/project.pbxproj").read_text()
        for name in ("BrowserAgent", "BrowserView", "Artifacts", "ArtifactViews"):
            self.assertIn(name + ".swift in Sources", project)


if __name__ == "__main__":
    unittest.main()
