"""轻量项目预检：只检查源文件、XML 和升级 SQL，不执行 Gradle/本地构建。"""
from pathlib import Path
import re
import sqlite3
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ANDROID = "{http://schemas.android.com/apk/res/android}"


def check():
    required = [
        ".github/workflows/build.yml", "gradlew", "gradle/wrapper/gradle-wrapper.jar",
        "app/debug.keystore", "app/src/main/java/com/lxstats/RecorderService.kt",
        "app/src/main/java/com/lxstats/RecoveryPolicy.kt",
        "app/src/main/java/com/lxstats/RecordingStore.kt",
    ]
    for name in required:
        assert (ROOT / name).is_file(), f"Missing: {name}"
    xml_files = list((ROOT / "app/src").rglob("*.xml"))
    for path in xml_files:
        ET.parse(path)
    manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
    receiver = manifest.find("application/receiver")
    assert receiver is not None and receiver.get(ANDROID + "exported") == "false"
    for node in manifest.findall("application/service"):
        name = node.get(ANDROID + "name", "")
        assert (ROOT / "app/src/main/java/com/lxstats" / (name.lstrip(".") + ".kt")).exists(), name
    # 捕获误写到 Kotlin 普通字符串中的裸换行（注释和三引号文本排除）。
    for path in (ROOT / "app/src").rglob("*.kt"):
        text = path.read_text()
        text = re.sub(r'/\*.*?\*/|//[^\n]*|""".*?"""', '', text, flags=re.S)
        for match in re.finditer(r'"(?:\\.|[^"\\])*"', text):
            assert "\n" not in match.group(), f"Raw newline in Kotlin string: {path.name}"
    # 直接验证心跳迁移 SQL 不破坏已有统计数据。
    con = sqlite3.connect(":memory:")
    con.execute("CREATE TABLE daily(date TEXT PRIMARY KEY,ms INTEGER NOT NULL)")
    con.execute("INSERT INTO daily VALUES('2026-01-01',1234)")
    con.execute("CREATE TABLE live(id INTEGER PRIMARY KEY,tick_at INTEGER)")
    con.execute("INSERT INTO live VALUES(1,1000)")
    source = (ROOT / "app/src/main/java/com/lxstats/StatsDb.kt").read_text()
    sql = re.search(r'db.execSQL\("(ALTER TABLE live[^"\n]+)"\)', source).group(1)
    con.execute(sql)
    assert con.execute("SELECT written_at FROM live").fetchone() == (0,)
    assert con.execute("SELECT ms FROM daily").fetchone() == (1234,)
    con.close()
    print(f"Project preflight passed: {len(xml_files)} XML files, Kotlin string check, heartbeat migration SQL")


if __name__ == "__main__":
    check()