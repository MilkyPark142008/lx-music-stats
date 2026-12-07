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
        "app/src/main/java/com/lxstats/RecordingStatus.kt",
        "app/src/main/java/com/lxstats/ServiceDiagnostics.kt",
        "app/src/main/java/com/lxstats/ServiceHealth.kt",
        "app/src/main/java/com/lxstats/StatusService.kt",
        "app/src/main/java/com/lxstats/StatsTileService.kt",
        "app/src/main/java/com/lxstats/RecorderBinding.kt",
        "app/src/test/java/com/lxstats/RecorderBindingTest.kt",
        "app/src/test/java/com/lxstats/ServiceHealthTest.kt",
        "app/src/test/java/com/lxstats/KeepAliveAlarmTest.kt",
        "tools/collect_background.sh",
    ]
    for name in required:
        assert (ROOT / name).is_file(), f"Missing: {name}"
    xml_files = list((ROOT / "app/src").rglob("*.xml"))
    for path in xml_files:
        ET.parse(path)
    manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
    # 高级权限为明确的单点 Lint 例外，禁止把抑制扩大到整个 Manifest。
    tools_ignore = "{http://schemas.android.com/tools}ignore"
    assert manifest.get(tools_ignore) is None, "Do not suppress Lint on the manifest root"
    protected = [node for node in manifest.findall("uses-permission")
                 if node.get(ANDROID + "name") == "android.permission.WRITE_SECURE_SETTINGS"]
    assert len(protected) == 1 and protected[0].get(tools_ignore) == "ProtectedPermissions"
    assert all(node is protected[0] for node in manifest.iter()
               if "ProtectedPermissions" in (node.get(tools_ignore) or "").split(",")), \
        "ProtectedPermissions must only be suppressed on WRITE_SECURE_SETTINGS"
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
    counted_sql = re.search(r'db.execSQL\("(ALTER TABLE live ADD COLUMN counted_at[^"\n]+)"\)', source).group(1)
    con.execute(counted_sql)
    assert con.execute("SELECT counted_at FROM live").fetchone() == (0,)
    con.execute("CREATE TABLE service_diagnostics(id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, kind TEXT NOT NULL, detail TEXT NOT NULL)")
    for i in range(105):
        con.execute("INSERT INTO service_diagnostics(at,kind,detail) VALUES(?,?,?)", (i, "EVENT", str(i)))
        con.execute("DELETE FROM service_diagnostics WHERE id NOT IN (SELECT id FROM service_diagnostics ORDER BY id DESC LIMIT 100)")
    assert con.execute("SELECT COUNT(*),MIN(at),MAX(at) FROM service_diagnostics").fetchone() == (100, 5, 104)
    assert con.execute("SELECT ms FROM daily").fetchone() == (1234,)
    # 静态验证界面退出不停止服务、清理任务不重置已有统计。
    for name, process in ((".RecorderService", ":stats"), (".StatsListenerService", ":listener")):
        service = next(node for node in manifest.findall("application/service") if node.get(ANDROID + "name") == name)
        assert service.get(ANDROID + "stopWithTask") == "false"
        assert service.get(ANDROID + "process") == process
    receiver = next(node for node in manifest.findall("application/receiver") if node.get(ANDROID + "name") == ".BootReceiver")
    assert receiver.get(ANDROID + "process") == ":listener"
    recorder = (ROOT / "app/src/main/java/com/lxstats/RecorderService.kt").read_text()
    removed = recorder.split("override fun onTaskRemoved", 1)[1].split("override fun onDestroy", 1)[0]
    assert "stopSelf" not in removed and "endSession" not in removed and "safeTick()" in removed
    keep_alive = (ROOT / "app/src/main/java/com/lxstats/KeepAlive.kt").read_text()
    pulse = keep_alive.split("fun pulse(", 1)[1].split("fun listenerGranted", 1)[0]
    assert not re.search(r'\bschedule\(', pulse), "Heartbeat must not postpone the periodic alarm"
    assert "OverlappingFileLockException" in pulse, "Same-process lock contention must retain follow-up"
    receiver_source = (ROOT / "app/src/main/java/com/lxstats/BootReceiver.kt").read_text()
    assert "KeepAlive.schedule(app)" in receiver_source, "Alarm delivery must renew the periodic fallback"
    # 保活组件注册和边界：状态服务与计时进程隔离，磁贴由系统绑定。
    status_service = next(node for node in manifest.findall("application/service") if node.get(ANDROID + "name") == ".StatusService")
    assert status_service.get(ANDROID + "process") == ":status"
    assert status_service.get(ANDROID + "stopWithTask") == "false"
    assert status_service.get(ANDROID + "exported") == "false"
    assert status_service.get(ANDROID + "foregroundServiceType") == "specialUse"
    tile_service = next(node for node in manifest.findall("application/service") if node.get(ANDROID + "name") == ".StatsTileService")
    assert tile_service.get(ANDROID + "permission") == "android.permission.BIND_QUICK_SETTINGS_TILE"
    status_source = (ROOT / "app/src/main/java/com/lxstats/StatusService.kt").read_text()
    assert "ServiceHealth.CHECK_MS" in status_source and "START_STICKY" in status_source
    assert "setOngoing(true)" in status_source and "KeepAlive.pulse" in status_source
    assert "WakeLock" not in status_source and "RecordingStore" not in status_source
    assert "statusMissing" in pulse and "StatusService.ensureStarted(app)" in pulse
    assert "listenerMissing" in pulse and "通知监听失联" in pulse
    listener_source = (ROOT / "app/src/main/java/com/lxstats/StatsListenerService.kt").read_text()
    assert 'HandlerThread("lxstats-listener")' in listener_source
    assert 'RecorderBinding(this, "listener")' in listener_source
    assert "ServiceHealth.LISTENER" in listener_source and "KeepAlive.pulse" in listener_source
    assert "SecureToggle.rebindListener(this)" in listener_source
    assert "listenerConnectedInProcess" in receiver_source and "isConnectedInProcess()" in listener_source
    binding_source = (ROOT / "app/src/main/java/com/lxstats/RecorderBinding.kt").read_text()
    assert "Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT" in binding_source
    assert "onBindingDied" in binding_source and "onNullBinding" in binding_source
    assert "private val recheck = Runnable { updateBinding() }" in binding_source
    assert "connection !== this" in binding_source and "connection !== failedConnection" in binding_source
    assert "recorderBinding.close()" in status_source
    guard_source = (ROOT / "app/src/main/java/com/lxstats/GuardAccessibilityService.kt").read_text()
    assert 'RecorderBinding(this, "guard")' in guard_source and "recorderBinding?.close()" in guard_source
    safe_tick = recorder.split("private fun safeTick()", 1)[1].split("private fun tick()", 1)[0]
    assert "KeepAlive.pulse" not in safe_tick and "ServiceHealth.online" not in safe_tick
    assert 'HandlerThread("lxstats-recorder-health")' in recorder
    assert "healthWorker?.removeCallbacksAndMessages(null)" in recorder
    assert "serviceBinder else null" in recorder
    assert "STATUS_START_REJECTED" in status_source and "STATUS_FOREGROUND_FAILED" in status_source
    health_source = (ROOT / "app/src/main/java/com/lxstats/ServiceHealth.kt").read_text()
    for sql in re.findall(r'db.execSQL\("(CREATE TABLE[^"\n]+)"\)', health_source):
        con.execute(sql)
    con.execute("INSERT INTO options VALUES('persistent_notification',0)")
    con.execute("INSERT INTO heartbeat VALUES('guard',1000,2000,1)")
    assert con.execute("SELECT value FROM options").fetchone() == (0,)
    assert con.execute("SELECT ms FROM daily").fetchone() == (1234,)
    upgrade = source.split("override fun onUpgrade", 1)[1].split("private fun createDiagnosticsTable", 1)[0]
    assert not re.search(r'DROP\s+TABLE|DELETE\s+FROM', upgrade, re.I), "Upgrade must preserve recordings"
    con.close()
    print(f"Project preflight passed: {len(xml_files)} XML files, Kotlin string check, migration SQL, diagnostic retention, task/alarm invariants (not a build)")


if __name__ == "__main__":
    check()