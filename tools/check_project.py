"""Source-only preflight for the root LXstats/LXstats project. Never invokes Gradle."""
from pathlib import Path
import re
import sqlite3
import xml.etree.ElementTree as ET
import hashlib

ROOT = Path(__file__).resolve().parents[1]
KOTLIN = ROOT / "core/src/main/java"
ANDROID = "{http://schemas.android.com/apk/res/android}"


def check():
    required = [
        "settings.gradle.kts", "build.gradle.kts", "gradlew",
        "gradle/wrapper/gradle-wrapper.jar", ".github/workflows/build.yml",
        "core/build.gradle.kts", "app/build.gradle.kts",
        "app/debug.keystore", "app/src/main/AndroidManifest.xml",
        "core/src/main/aidl/com/lxstats/runtime/ipc/IPrivilegeShizukuStartService.aidl",
    ]
    for name in required:
        assert (ROOT / name).is_file(), f"Missing: {name}"
    wrapper = ROOT / "gradle/wrapper/gradle-wrapper.jar"
    assert hashlib.sha256(wrapper.read_bytes()).hexdigest() == "3b8a25775a69158b5ad2b1d17a80a88dc7b40a352a73eb27d06c612a7ce68e98", "Wrapper differs from official distribution"
    properties = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text()
    assert "gradle-9.8.2-bin.zip" in properties
    assert "21bd5da2de49b642904077f38c0efdc7778e92b3ed0889392dca61b97e389607" in properties
    assert (ROOT / "core/src/main/AndroidManifest.xml").is_file()
    settings = (ROOT / "settings.gradle.kts").read_text()
    assert 'include(":app", ":core")' in settings
    application_build = (ROOT / "app/build.gradle.kts").read_text()
    assert 'applicationId = "com.lxstats"' in application_build
    assert 'applicationIdSuffix' not in application_build

    classes = set()
    packages = {}
    files = list(KOTLIN.rglob("*.kt"))
    assert files, "No production Kotlin sources"
    for path in files:
        text = path.read_text()
        imports = re.findall(r'^import\s+([^\n]+)', text, re.M)
        assert len(imports) == len(set(imports)), f"Duplicate Kotlin import: {path.name}"
        package = re.search(r'^package\s+([\w.]+)', text, re.M).group(1)
        classes.update(package + "." + name for name in re.findall(r'\bclass\s+(\w+)', text))
        symbols = packages.setdefault(package, set())
        symbols.update(re.findall(r'(?:class|object|val|var)\s+(\w+)', text))
        symbols.update(re.findall(r'fun\s+(?:<[^>]+>\s*)?(?:\w+\.)?(\w+)\s*\(', text))
        for removed in ["SubscriptionRepository", "MatchingRuntime", "ActionPerformer",
                        "rootInActiveWindow", "dispatchGesture", "RecorderBinding",
                        "KeepAlive.", "ServiceHealth", "RecoveryPolicy"]:
            assert removed not in text, f"Removed engine reference: {path.name}: {removed}"
    # AIDL interfaces are generated during CI rather than declared in Kotlin.
    for path in (ROOT / "core/src/main/aidl").rglob("*.aidl"):
        text = path.read_text()
        package = re.search(r"package\s+([\w.]+)", text).group(1)
        packages.setdefault(package, set()).update(re.findall(r"interface\s+(\w+)", text))
    for path in files:
        for reference in re.findall(
            r'^import\s+(com\.lxstats\.[\w.*]+)',
            path.read_text(), re.M
        ):
            package, _, symbol = reference.rpartition(".")
            assert symbol == "*" or symbol in packages.get(package, set()), f"Missing local import: {reference}"

    xml_files = list((ROOT / "app/src").rglob("*.xml"))
    for path in xml_files:
        ET.parse(path)
    manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
    app = manifest.find("application")
    assert app.get(ANDROID + "name") in classes
    assert app.get(ANDROID + "icon") == "@mipmap/ic_launcher"
    assert app.get(ANDROID + "roundIcon") == "@mipmap/ic_launcher_round"
    for component in app:
        if component.tag in ("service", "activity", "receiver"):
            assert component.get(ANDROID + "name") in classes
    service = next(node for node in app.findall("service")
                   if node.get(ANDROID + "name") == "com.lxstats.runtime.service.StatusService")
    assert service.get(ANDROID + "stopWithTask") == "false"
    assert service.get(ANDROID + "foregroundServiceType") == "specialUse"
    assert service.get(ANDROID + "permission") == "android.permission.DUMP"
    a11y = ET.parse(ROOT / "app/src/main/res/xml/a11y_info_standard.xml").getroot()
    for key in ("canRetrieveWindowContent", "canPerformGestures", "canTakeScreenshot"):
        assert a11y.get(ANDROID + key) == "false"
    for name in ("StatsDb.kt", "PlaybackRecorder.kt", "PlaybackTiming.kt", "RecordingStore.kt"):
        assert (KOTLIN / "com/lxstats" / name).is_file()
    for name in ("PrivilegeRecovery.kt", "PrivilegeOwnerLifecycle.kt", "RuntimeServiceControl.kt"):
        assert (KOTLIN / "com/lxstats/runtime/priv" / name).is_file()

    # Validate migration SQL against an isolated in-memory database, never user statistics.
    source = (KOTLIN / "com/lxstats/StatsDb.kt").read_text()
    assert '"lxstats.db", null, 5' in source
    upgrade = source.split("override fun onUpgrade", 1)[1].split("private fun createDiagnosticsTable", 1)[0]
    assert not re.search(r'DROP\s+TABLE|DELETE\s+FROM', upgrade, re.I)
    with sqlite3.connect(":memory:") as db:
        db.execute("CREATE TABLE daily(date TEXT PRIMARY KEY,ms INTEGER NOT NULL)")
        db.execute("INSERT INTO daily VALUES('2026-01-01',1234)")
        db.execute("CREATE TABLE live(id INTEGER PRIMARY KEY,tick_at INTEGER)")
        db.execute("INSERT INTO live VALUES(1,1000)")
        for field in ("written_at", "counted_at"):
            sql = re.search(r'db.execSQL\("(ALTER TABLE live ADD COLUMN ' + field + r'[^"\n]+)"\)', source).group(1)
            db.execute(sql)
            assert db.execute(f"SELECT {field} FROM live").fetchone() == (0,)
        assert db.execute("SELECT ms FROM daily").fetchone() == (1234,)
    workflow = (ROOT / ".github/workflows/build.yml").read_text()
    assert ":core:testDebugUnitTest" in workflow
    assert "app/build/outputs/apk/debug/app-debug.apk" in workflow
    assert "'platforms;android-37.0'" in workflow, "API 37 SDK package must include .0"
    assert "'platforms;android-37'" not in workflow, "Invalid SDK package name"
    assert "sdk-install.log" in workflow, "Missing SDK installation diagnostics"
    print(f"Source preflight passed: {len(files)} Kotlin files, {len(xml_files)} XML files, components, imports and migration SQL")
    print("No build, dependency resolution, APK generation or device test was performed")


if __name__ == "__main__":
    check()
