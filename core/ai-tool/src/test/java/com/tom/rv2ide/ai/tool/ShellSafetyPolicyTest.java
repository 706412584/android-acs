package com.tom.rv2ide.ai.tool;

import static org.junit.jupiter.api.Assertions.*;

import com.tom.rv2ide.ai.tool.api.ToolCall;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

final class ShellSafetyPolicyTest {
  private static final String VD_SHA =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  private static class Settings implements ToolSettingsPort {
    int confirmations;
    boolean allow = true;
    String permissionMode = PERMISSION_AUTO;
    boolean privilegedUnrestricted = false;
    Runnable duringApproval = () -> {};
    @Override public String getPermissionMode() { return permissionMode; }
    @Override public boolean isPrivilegedUnrestricted() { return privilegedUnrestricted; }
    @Override public boolean areDangerousToolsConfirmed() { return true; }
    @Override public boolean hasDangerousToolRule(String key) { return true; }
    @Override public boolean isUserApplication(String pkg) { return "com.example.app".equals(pkg); }
    @Override public boolean isDeviceArtifactPath(String path) {
      return "/app/phone/screen_1.png".equals(path) || "/app/phone/acs_ui_dump_1_1.xml".equals(path);
    }
    @Override public boolean isVdArtifactPath(String path) {
      return "/app/vd/frame-1234abcd.png".equals(path);
    }
    @Override public boolean isVdRunnerSourcePath(String path) {
      return "/app/vd/acs-vd.jar".equals(path);
    }
    @Override public boolean isVdRunnerDigest(String sha256) {
      return VD_SHA.equals(sha256);
    }
    @Override public boolean confirmExecution(ControlledShellBackend.Approval request) {
      confirmations++;
      assertFalse(request.fingerprint.isEmpty());
      assertTrue(request.displayText().contains(request.executionId));
      duringApproval.run();
      return allow;
    }
  }

  private static final class Backend implements ShellBackend {
    int executions;
    Identity current;
    ShellRequest last;
    boolean present = true;
    Backend(int uid) { current = new Identity(uid, "binding-1"); }
    @Override public String id() { return "fake"; }
    @Override public String displayName() { return "假后端"; }
    @Override public boolean isAvailable() { return present; }
    @Override public boolean isPresent() { return present; }
    @Override public String unavailableReason() { return "不可用"; }
    @Override public Identity identity() { return current; }
    @Override public ShellRequest.ShellResult execute(ShellRequest request, ShellRequest.ShellOutputSink sink) {
      executions++;
      last = request;
      assertTrue(request.matchesIdentity(current));
      return new ShellRequest.ShellResult(0, "done", "", false, false);
    }
  }

  private ToolContext context(Settings settings, ToolExecutionAuditPort audit, AtomicBoolean cancelled) {
    return ToolContext.builder().homePath("/w").conversationId("c").settings(settings)
        .executionScope(ToolExecutionScope.forRun("c", audit, cancelled::get).child("call", "test_tool")).build();
  }

  private static Process shell(String script) throws IOException {
    boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
    return windows
        ? new ProcessBuilder("cmd", "/c", script).start()
        : new ProcessBuilder("/bin/sh", "-c", script).start();
  }

  @Test void rootOnlyAcceptsCompletePositiveGrammar() {
    Settings settings = new Settings();
    for (int uid : new int[] {0, 2000}) {
      for (String command : List.of("id", "/system/bin/id -u", "getprop ro.build.version.sdk", "ps -A",
          "dumpsys battery", "dumpsys activity activities", "dumpsys gfxinfo com.example.app",
          "logcat -d -t 200 -b crash -v threadtime '*:E'", "cat /proc/meminfo", "wm size",
          "screencap -p /app/phone/screen_1.png", "uiautomator dump /app/phone/acs_ui_dump_1_1.xml")) {
        var decision = ShellSafetyPolicy.classify(command, uid, settings);
        assertEquals(ShellSafetyPolicy.Tier.DIAGNOSTIC, decision.tier, command);
        assertTrue(decision.command.startsWith("'/system/bin/"), command);
      }
      for (String command : List.of("am start -W -n com.example.app/.Main", "am force-stop com.example.app",
          "pm clear com.example.app", "input tap 100 200", "input swipe 1 2 3 4 500",
          "input keyevent BACK", "input text 'hello%sit'\\''s'", "settings put system screen_brightness 100")) {
        assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE,
            ShellSafetyPolicy.classify(command, uid, settings).tier, command);
      }
    }
  }

  @Test void unknownDestructiveAndCompoundCommandsNeverCreateProcess() {
    for (int uid : new int[] {0, 2000}) {
      Settings settings = new Settings();
      Backend backend = new Backend(uid);
      ControlledShellBackend controlled = new ControlledShellBackend(backend,
          context(settings, event -> {}, new AtomicBoolean()));
      for (String command : List.of("frida-server -v", "/data/local/tmp/frida-server --version",
          "su -c id", "sh -c id", "python /tmp/script.py", "dumpsys battery set level 50",
          "dumpsys activity kill-all", "settings put global adb_enabled 0", "pm clear com.android.systemui",
          "am force-stop com.android.systemui", "unknown --help", "kill -9 1", "setenforce 0",
          "reboot", "dd if=/tmp/x of=/dev/block/sda", "rm -rf /system", "id; id",
          "id | cat", "id > /tmp/x", "id &", "$(id)", "id\nid", "id `id`", "id $UID",
          "logcat -d", "logcat -c", "logcat -d -t 0", "logcat -d -t 20 -f /tmp/x",
          "screencap -p /system/x", "uiautomator dump /sdcard/x", "input keyevent 26")) {
        assertFalse(controlled.execute(new ShellRequest(command, "/w", 1000, null), null).isSuccess(), command);
      }
      assertEquals(0, backend.executions);
      assertEquals(0, settings.confirmations);
    }
  }

  @Test void compatibilityRequiresEveryApprovalAndBlocksKnownElevation() {
    Settings settings = new Settings();
    Backend backend = new Backend(10234);
    ControlledShellBackend controlled = new ControlledShellBackend(backend,
        context(settings, event -> {}, new AtomicBoolean()));
    ShellRequest request = new ShellRequest("printf hello", "/w", 1000, null);
    assertTrue(controlled.execute(request, null).isSuccess());
    assertTrue(controlled.execute(request, null).isSuccess());
    assertEquals(2, settings.confirmations);
    settings.allow = false;
    assertFalse(controlled.execute(request, null).isSuccess());
    for (String command : List.of("su -c id", "python -c 'import os; os.system(\"reboot\")'",
        "dd if=x of=/dev/block/sda", "rm -rf /system", "setenforce 0")) {
      assertFalse(controlled.execute(new ShellRequest(command, "/w", 1000, null), null).isSuccess());
    }
    assertEquals(2, backend.executions);
  }

  @Test void approvalCannotSurviveIdentityChangeOrCancellation() {
    Settings settings = new Settings();
    Backend backend = new Backend(0);
    AtomicBoolean cancelled = new AtomicBoolean();
    ControlledShellBackend controlled = new ControlledShellBackend(backend,
        context(settings, event -> {}, cancelled));
    ShellRequest request = new ShellRequest("input tap 1 2", "/w", 1000, null);
    settings.duringApproval = () -> backend.current = new ShellBackend.Identity(0, "binding-2");
    assertFalse(controlled.execute(request, null).isSuccess());
    settings.duringApproval = () -> cancelled.set(true);
    assertFalse(controlled.execute(request, null).isSuccess());
    assertEquals(0, backend.executions);
  }

  @Test void preparedTicketIsSingleUseAndRechecksAtDispatch() {
    Settings settings = new Settings();
    Backend backend = new Backend(0);
    List<ToolExecutionAuditPort.Event> events = new ArrayList<>();
    ControlledShellBackend controlled = new ControlledShellBackend(backend,
        context(settings, events::add, new AtomicBoolean()));
    var request = new ShellRequest("id -u", "/w", 1000, null);
    var ticket = controlled.prepare(request);
    assertTrue(ticket.execute(null, null).isSuccess());
    assertFalse(ticket.execute(null, null).isSuccess());
    assertEquals(1, backend.executions);
    assertEquals("'/system/bin/id' '-u'", backend.last.getCommand());
    assertEquals(ToolExecutionAuditPort.Stage.FINISHED, events.get(events.size() - 1).getStage());
    ticket = controlled.prepare(request);
    backend.current = new ShellBackend.Identity(2000, "new-service");
    assertFalse(ticket.execute(null, null).isSuccess());
    assertEquals(1, backend.executions);
  }

  @Test void unknownIdentityMissingScopeAndAuditFailureFailClosed() {
    Settings settings = new Settings();
    Backend backend = new Backend(-1);
    var request = new ShellRequest("id", "/w", 1000, null);
    assertFalse(new ControlledShellBackend(backend, null).execute(request, null).isSuccess());
    assertFalse(new ControlledShellBackend(backend,
        context(settings, event -> {}, new AtomicBoolean())).execute(request, null).isSuccess());
    backend.current = new ShellBackend.Identity(0, "known");
    ControlledShellBackend controlled = new ControlledShellBackend(backend,
        context(settings, event -> {
          if (event.getStage() == ToolExecutionAuditPort.Stage.DISPATCHING) throw new IOException("disk full");
        }, new AtomicBoolean()));
    assertThrows(ToolExecutionScope.AuditFailure.class, () -> controlled.execute(request, null));
    assertEquals(0, backend.executions);
  }

  @Test void controlledRegistryNeverFallsBack() {
    ShellBackendRegistry registry = new ShellBackendRegistry();
    Backend missing = new Backend(10234);
    missing.present = false;
    registry.register(missing);
    registry.register(new RootShellBackend());
    assertFalse(registry.forCall(null).resolveActive().isUsable());
    assertFalse(registry.forCall(null).resolve("absent").isUsable());
  }

  @Test void actualFridaToolIsDeniedEvenWhenOuterInvocationWasConfirmed() {
    Backend backend = new Backend(0);
    ShellBackendRegistry shells = new ShellBackendRegistry();
    shells.register(backend);
    ToolRegistry tools = new ToolRegistry();
    tools.register(new FridaHookTool(shells));
    ToolExecutor executor = new ToolExecutor(tools, null, null);
    Settings settings = new Settings();
    ToolContext context = context(settings, event -> {}, new AtomicBoolean());
    ToolCall call = new ToolCall("f", "frida_hook", "{\"action\":\"ps\"}");
    assertTrue(executor.execute(call, context).isError());
    assertTrue(executor.executeConfirmed(call, context).isError());
    assertEquals(0, backend.executions);
    assertEquals(0, settings.confirmations);
  }

  @Test void scriptChangedAfterApprovalNeverDispatches(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
    java.nio.file.Path script = temp.resolve("script.py");
    java.nio.file.Files.writeString(script, "print(1)");
    Settings settings = new Settings();
    Backend backend = new Backend(10234);
    ControlledShellBackend controlled = new ControlledShellBackend(backend,
        context(settings, event -> {}, new AtomicBoolean()));
    var ticket = controlled.prepare(new ShellRequest("python '" + script.toString().replace('\\', '/') + "'", temp.toString(), 1000, null));
    java.nio.file.Files.writeString(script, "print(2)");
    assertThrows(SecurityException.class, () -> ticket.execute(null, null));
    assertEquals(0, backend.executions);
  }

  @Test void genericCodeNeverRunsUnderPrivilegedIdentity() {
    Settings settings = new Settings();
    ToolContext context = context(settings, event -> {}, new AtomicBoolean());
    for (int uid : new int[] {-1, 0, 2000}) {
      assertFalse(ControlledShellBackend.confirmCode(context, "python", uid, "print(1)", "/w"));
    }
    assertFalse(ControlledShellBackend.confirmCode(context, "python", 10234, "os.system('su -c id')", "/w"));
    assertEquals(0, settings.confirmations);
  }

  private static final String VD_LAUNCH =
      "CLASSPATH=/data/local/tmp/acs-vd.jar ACS_VD_JAR_SHA256=" + VD_SHA
          + " setsid app_process / com.tom.rv2ide.vd.VdMain "
          + "1080 1920 440 \"/app/vd/frame-1234abcd.png\" /data/local/tmp/acs-vd.shot "
          + "> /data/local/tmp/acs-vd.log 2>&1 < /dev/null &";

  @Test void vscreenLaunchOnlyMatchesExactFixedShape() {
    Settings settings = new Settings();
    var raw2000 = ShellSafetyPolicy.classify(VD_LAUNCH, 2000, settings);
    assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE, raw2000.tier);
    assertEquals(VD_LAUNCH, raw2000.command);
    // 降权包装只对 uid 0 放行，且 wrapper 已包含 su（必须先于提权黑名单判定）。
    String wrapped = "su 2000 -g 1015 -G 1078 sh -c '" + VD_LAUNCH + "'";
    assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE,
        ShellSafetyPolicy.classify(wrapped, 0, settings).tier);
    String wrappedSbin = "/sbin/su 2000 -g 1015 -G 1078 sh -c '" + VD_LAUNCH + "'";
    var rootDecision = ShellSafetyPolicy.classify(wrappedSbin, 0, settings);
    assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE, rootDecision.tier);
    assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE,
        ShellSafetyPolicy.classify(rootDecision.command, 0, settings).tier);
    assertEquals(ShellSafetyPolicy.Tier.DENY, ShellSafetyPolicy.classify(wrapped, 2000, settings).tier);
    assertEquals(ShellSafetyPolicy.Tier.DENY, ShellSafetyPolicy.classify(VD_LAUNCH, 0, settings).tier);

    for (String tampered : List.of(
        VD_LAUNCH.replace("com.tom.rv2ide.vd.VdMain", "com.evil.Main"),
        VD_LAUNCH.replace("/data/local/tmp/acs-vd.jar", "/data/local/tmp/evil.jar"),
        VD_LAUNCH.replace("/app/vd/frame-1234abcd.png", "/data/local/tmp/evil.png"),
        VD_LAUNCH.replace("/app/vd/frame-1234abcd.png", "/app/vd/acs-vd.jar"),
        VD_LAUNCH.replace(VD_SHA, "b".repeat(64)),
        VD_LAUNCH.replace("1080 1920 440", "0 1920 340"),
        VD_LAUNCH.replace("1080 1920 440", "999999 1920 340"),
        VD_LAUNCH + " ; id",
        VD_LAUNCH.replace(" > /data/local/tmp/acs-vd.log", " > /data/local/tmp/evil.log"),
        VD_LAUNCH.replace("/app/vd/frame-1234abcd.png", "/app/vd/frame-1234abcd.png\"; id; \""),
        VD_LAUNCH.replace("/data/local/tmp/acs-vd.shot", "/data/local/tmp/evil.shot"),
        "su 2000 -g 1015 -G 1078 sh -c 'id'",
        // 旧包装（缺 ext_data_rw 组）不再放行：Android 11+ 写 App 外部目录会 EACCES。
        "su 2000 -g 1015 sh -c '" + VD_LAUNCH + "'",
        "/tmp/su 2000 -g 1015 -G 1078 sh -c '" + VD_LAUNCH + "'",
        "su 2000 -g 1015 -G 1078 sh -c '" + VD_LAUNCH + "' ; id")) {
      assertEquals(ShellSafetyPolicy.Tier.DENY,
          ShellSafetyPolicy.classify(tampered, tampered.startsWith("su ") ? 0 : 2000, settings).tier,
          tampered);
    }
  }

  @Test void vscreenCommandsAreNarrowlyAllowed() {
    Settings settings = new Settings();
    for (String read : List.of(
        "md5sum /data/local/tmp/acs-vd.jar",
        "cat /data/local/tmp/acs-vd.log",
        "ls /sbin/su /system/bin/su /system/xbin/su /debug_ramdisk/su /data/adb/magisk/su",
        "ps -A -o args",
        "dumpsys SurfaceFlinger",
        "dumpsys SurfaceFlinger --display-id",
        "dumpsys input_method",
        "touch /data/local/tmp/acs-vd.shot")) {
      var decision = ShellSafetyPolicy.classify(read, 2000, settings);
      assertEquals(ShellSafetyPolicy.Tier.DIAGNOSTIC, decision.tier, read);
      // 规范化的命令在 Prepared 派发前会再次过策略，必须仍被放行而不是 DENY。
      assertNotEquals(ShellSafetyPolicy.Tier.DENY,
          ShellSafetyPolicy.classify(decision.command, 2000, settings).tier, read);
    }
    for (String modify : List.of(
        "cp '/app/vd/acs-vd.jar' /data/local/tmp/acs-vd.jar",
        "chmod 644 /data/local/tmp/acs-vd.jar",
        "rm -f /data/local/tmp/acs-vd.stop /data/local/tmp/acs-vd.log",
        "touch /data/local/tmp/acs-vd.stop",
        "wm size -d 8 1080x1920",
        "wm density -d 8 440",
        "am start --display 8 -f 0x10000000 -n com.example.app/.Main",
        "input -d 8 tap 100 200",
        "input -d 8 swipe 1 2 3 4 500",
        "input -d 8 keyevent BACK",
        "input -d 8 keyevent KEYCODE_BACK",
        "input -d 8 keyevent 279",
        "input -d 8 keyevent PASTE",
        "input -d 8 text 'hello%s'",
        "input keyevent KEYCODE_BACK")) {
      var decision = ShellSafetyPolicy.classify(modify, 2000, settings);
      assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE, decision.tier, modify);
      assertNotEquals(ShellSafetyPolicy.Tier.DENY,
          ShellSafetyPolicy.classify(decision.command, 2000, settings).tier, modify);
    }
    for (String denied : List.of(
        "md5sum /data/local/tmp/other.jar",
        "cat /data/local/tmp/other.log",
        "ls /sbin/sh",
        "cp '/tmp/evil.jar' /data/local/tmp/acs-vd.jar",
        "cp '/app/vd/frame-1234abcd.png' /data/local/tmp/acs-vd.jar",
        "cp '/app/vd/acs-vd.jar' /data/local/tmp/other.jar",
        "chmod 777 /data/local/tmp/acs-vd.jar",
        "rm -rf /data/local/tmp/acs-vd.log",
        "touch /data/local/tmp/evil",
        "wm size -d 0 1080x1920",
        "wm size -d 8 0x1920",
        "wm density -d 0 440",
        "am start --display 0 -f 0x10000000 -n com.example.app/.Main",
        "am start --display 8 -f 0x10000001 -n com.example.app/.Main",
        "am start --display 8 -f 0x10000000 -n com.android.systemui/.Main",
        "input -d 0 tap 100 200",
        "input -d 8 tap -5 5",
        "input -d 8 keyevent 26",
        "input -d 8 keyevent KEYCODE_26",
        "input keyevent 26",
        "input keyevent 279",
        "input keyevent KEYCODE_PASTE",
        "input -d 8 tap 100")) {
      assertEquals(ShellSafetyPolicy.Tier.DENY,
          ShellSafetyPolicy.classify(denied, 2000, settings).tier, denied);
    }
  }

  @Test void privilegedUnrestrictedBypassesWhitelistOnlyInUnlimitedMode() {
    Settings settings = new Settings();
    settings.privilegedUnrestricted = true;
    // 非 unlimited 模式不生效。
    assertEquals(ShellSafetyPolicy.Tier.DENY,
        ShellSafetyPolicy.classify("sh -c id", 2000, settings).tier);
    settings.permissionMode = ToolSettingsPort.PERMISSION_UNLIMITED;
    for (int uid : new int[] {0, 2000}) {
      for (String command : List.of("sh -c id", "su -c id", "pm list packages", "reboot",
          "dd if=/tmp/x of=/dev/block/sda", "id; id", "id | cat", "rm -rf /system")) {
        var decision = ShellSafetyPolicy.classify(command, uid, settings);
        assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE, decision.tier, command);
        assertEquals(command, decision.command);
      }
    }
    // 仅放开 uid 0/2000；非特权身份与非法 uid 仍走原规则。
    assertEquals(ShellSafetyPolicy.Tier.DENY,
        ShellSafetyPolicy.classify("su -c id", 10123, settings).tier);
    assertEquals(ShellSafetyPolicy.Tier.DENY,
        ShellSafetyPolicy.classify("id", -1, settings).tier);
  }

  @Test void privilegedUnrestrictedSkipsConfirmationStdinAndFileChecks() {
    Settings settings = new Settings();
    settings.permissionMode = ToolSettingsPort.PERMISSION_UNLIMITED;
    settings.privilegedUnrestricted = true;
    Backend backend = new Backend(2000);
    List<ToolExecutionAuditPort.Event> events = new ArrayList<>();
    ControlledShellBackend controlled = new ControlledShellBackend(backend,
        context(settings, events::add, new AtomicBoolean()));
    String command = "sh -c 'id; rm -rf /data/local/tmp/x'";
    var result = controlled.execute(new ShellRequest(command, "/w", 1000, null), null);
    assertTrue(result.isSuccess());
    assertEquals(1, backend.executions);
    assertEquals(0, settings.confirmations);
    assertTrue(events.stream().anyMatch(e ->
        e.getStage() == ToolExecutionAuditPort.Stage.APPROVED
            && e.getDetails().optString("reason", "").contains("彻底放开")));

    var withStdin = controlled.execute(
        new ShellRequest("sh", "/w", 1000, "su -c id"), null);
    assertTrue(withStdin.isSuccess());
    assertEquals(2, backend.executions);
    assertEquals(0, settings.confirmations);
  }

  @Test void privilegedUnrestrictedOffStillRequiresConfirmationForPrivilegedCommands() {
    Settings settings = new Settings();
    settings.permissionMode = ToolSettingsPort.PERMISSION_UNLIMITED;
    Backend backend = new Backend(2000);
    ControlledShellBackend controlled = new ControlledShellBackend(backend,
        context(settings, event -> {}, new AtomicBoolean()));
    var result = controlled.execute(
        new ShellRequest("pm clear com.example.app", "/w", 1000, null), null);
    assertTrue(result.isSuccess());
    assertEquals(1, backend.executions);
    assertEquals(1, settings.confirmations);
  }

  @Test void privilegedUnrestrictedSkipsRootIdentityProbeConfirmation() {
    Settings settings = new Settings();
    settings.permissionMode = ToolSettingsPort.PERMISSION_UNLIMITED;
    settings.privilegedUnrestricted = true;
    RootShellBackend root = new RootShellBackend(
        List.of("/fake/su"),
        (argv, cwd, stdin) -> shell("echo 0"),
        5_000L, 60_000L, 10_000L);
    ControlledShellBackend controlled = new ControlledShellBackend(root,
        context(settings, event -> {}, new AtomicBoolean()));
    var result = controlled.execute(new ShellRequest("pm list packages", "/w", 1000, null), null);
    assertTrue(result.isSuccess());
    assertEquals(0, settings.confirmations);
  }

  @Test void privilegedUnrestrictedStillFailsWhenRootIdentityProbeFails() {
    Settings settings = new Settings();
    settings.permissionMode = ToolSettingsPort.PERMISSION_UNLIMITED;
    settings.privilegedUnrestricted = true;
    RootShellBackend root = new RootShellBackend(
        List.of("/fake/su"),
        (argv, cwd, stdin) -> shell("echo 2000"),
        5_000L, 60_000L, 10_000L);
    ControlledShellBackend controlled = new ControlledShellBackend(root,
        context(settings, event -> {}, new AtomicBoolean()));
    var result = controlled.execute(new ShellRequest("id", "/w", 1000, null), null);
    assertFalse(result.isSuccess());
    assertEquals(0, settings.confirmations);
  }

  @Test void rootIdentityProbeStillConfirmsWithoutUnrestrictedSwitch() {
    Settings settings = new Settings();
    settings.permissionMode = ToolSettingsPort.PERMISSION_UNLIMITED;
    RootShellBackend root = new RootShellBackend(
        List.of("/fake/su"),
        (argv, cwd, stdin) -> shell("echo 0"),
        5_000L, 60_000L, 10_000L);
    ControlledShellBackend controlled = new ControlledShellBackend(root,
        context(settings, event -> {}, new AtomicBoolean()));
    var result = controlled.execute(new ShellRequest("id", "/w", 1000, null), null);
    assertTrue(result.isSuccess());
    assertEquals(1, settings.confirmations);
  }

  @Test void restrictedRunDoesNotInheritPrivilegedUnrestricted() {
    Settings settings = new Settings();
    settings.permissionMode = ToolSettingsPort.PERMISSION_UNLIMITED;
    settings.privilegedUnrestricted = true;
    RunToolSettings restricted = new RunToolSettings(settings, null, true);
    assertFalse(restricted.isPrivilegedUnrestricted());
    assertEquals(ToolSettingsPort.PERMISSION_CONFIRM, restricted.getPermissionMode());
    assertEquals(ShellSafetyPolicy.Tier.DENY,
        ShellSafetyPolicy.classify("sh -c id", 2000, restricted).tier);
    RunToolSettings open = new RunToolSettings(settings, null, false);
    assertTrue(open.isPrivilegedUnrestricted());
    assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE,
        ShellSafetyPolicy.classify("sh -c id", 2000, open).tier);
  }

  @Test void autoApprovalIsRevokedWhenPolicyTightensBeforeDispatch() {
    Settings settings = new Settings();
    settings.permissionMode = ToolSettingsPort.PERMISSION_UNLIMITED;
    settings.privilegedUnrestricted = true;
    Backend backend = new Backend(2000);
    ControlledShellBackend controlled = new ControlledShellBackend(backend,
        context(settings, event -> {}, new AtomicBoolean()));
    var ticket = controlled.prepare(
        new ShellRequest("pm clear com.example.app", "/w", 1000, null));
    settings.privilegedUnrestricted = false;
    assertThrows(SecurityException.class, () -> ticket.execute(null, null));
    assertEquals(0, backend.executions);
    assertEquals(0, settings.confirmations);

    // 无限制模式下普通身份自动放行的命令，执行前切回逐次确认同样必须拒绝。
    settings.privilegedUnrestricted = false;
    Backend normal = new Backend(10234);
    ControlledShellBackend normalControlled = new ControlledShellBackend(normal,
        context(settings, event -> {}, new AtomicBoolean()));
    var normalTicket = normalControlled.prepare(
        new ShellRequest("python app.py", "/w", 1000, null));
    settings.permissionMode = ToolSettingsPort.PERMISSION_CONFIRM;
    assertThrows(SecurityException.class, () -> normalTicket.execute(null, null));
    assertEquals(0, normal.executions);
    assertEquals(0, settings.confirmations);
  }
}
