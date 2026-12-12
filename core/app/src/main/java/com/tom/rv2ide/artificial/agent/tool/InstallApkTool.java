/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent.tool;

import android.content.Context;
import com.tom.rv2ide.ai.tool.ApkFreshnessCheck;
import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import com.tom.rv2ide.projects.builder.BuildOutcome;
import com.tom.rv2ide.projects.builder.BuildService;
import io.github.miyazkaori.silentinstaller.SilentInstaller;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 安装 APK 到本机。
 *
 * <p>这是「运行 app 测试」闭环的第二步（构建 → 安装 → 启动 → 读日志）。
 *
 * <p><b>权限链路</b>：优先走 Shizuku 静默安装（需要用户已激活 Shizuku）；
 * 未激活时回退到系统安装器（会弹出确认界面，需要用户手动点确认）。
 * 结果里<b>必须如实报告实际走了哪条路径</b>——模型需要知道安装是否真正完成，
 * 否则会在应用还没装上时就去启动它。
 */
public final class InstallApkTool extends BaseTool {

  private static final Logger log = LoggerFactory.getLogger(InstallApkTool.class);

  /** 安装等待上限：2 分钟。 */
  private static final long INSTALL_TIMEOUT_MS = 120_000L;

  private final Context appContext;

  public InstallApkTool(Context context) {
    this.appContext = context.getApplicationContext();
  }

  @Override
  public String getName() {
    return "install_apk";
  }

  @Override
  public String getDescription() {
    return "把构建产出的 APK 安装到本机。"
        + "优先使用 Shizuku 静默安装；Shizuku 不可用时回退到系统安装器（需用户在界面上确认）。"
        + "结果会说明实际使用的安装方式。";
  }

  @Override
  public ToolCategory getCategory() {
    return ToolCategory.SYSTEM;
  }

  @Override
  public ToolDisplayCategory getDisplayCategory() {
    return ToolDisplayCategory.GENERIC;
  }

  @Override
  public boolean needsConfirmation() {
    // 安装应用会改变设备状态，确认模式下应经用户同意。
    return true;
  }

  @Override
  public JSONObject getParameters() throws org.json.JSONException {
    return new JSONObject()
        .put("type", "object")
        .put(
            "properties",
            new JSONObject()
                .put(
                    "apkPath",
                    new JSONObject()
                        .put("type", "string")
                        .put("description", "APK 文件的绝对路径，通常来自 gradle_build 的结果"))
                .put(
                    "useShizuku",
                    new JSONObject()
                        .put("type", "boolean")
                        .put("description", "是否尝试 Shizuku 静默安装，默认 true")))
        .put("required", new org.json.JSONArray().put("apkPath"));
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext context) {
    String apkPath = input.optString("apkPath", "").trim();
    if (apkPath.isEmpty()) {
      return error("apkPath 不能为空");
    }

    File apk = new File(apkPath);
    if (!apk.exists() || !apk.isFile()) {
      return error("APK 文件不存在: " + apkPath);
    }
    if (!apkPath.endsWith(".apk")) {
      return error("指定的文件不是 APK: " + apkPath);
    }

    // 独立核验产物是否可信，不采信模型的自述。
    // 实测：模型删掉编译错误后没有重新构建，却报告「构建成功、APK 已生成」，
    // 并引用了 9 小时前的旧 APK。装旧包会让后续测试在错误的产物上给出「通过」。
    ApkFreshnessCheck.Result freshness = checkFreshness(apk);
    if (!freshness.isInstallable()) {
      return error(freshness.getMessage());
    }

    boolean preferShizuku = input.optBoolean("useShizuku", true);

    if (context != null) {
      context.reportProgress("安装 APK: " + apk.getName());
    }

    if (context != null && context.getExecutionScope() != null) {
      com.tom.rv2ide.ai.tool.ShellBackendRegistry shells = PhoneShellRunner.defaultRegistry(appContext);
      shells.setActiveId(context.getSettings().getShellBackendId());
      PhoneShellRunner.Output output = PhoneShellRunner.exec(shells.forCall(context),
          "pm install -r '" + apk.getAbsolutePath().replace("'", "'\\''") + "'", INSTALL_TIMEOUT_MS);
      if (output.ok && output.stdout.trim().equals("Success")) {
        return ok("已通过受控后端安装：" + apk.getName());
      }
      // 受控后端失败 → 降级应用内 PackageInstaller 会话安装（不再直接报错终止）。
      // 降级原因如实报告：模型需要知道第一条路为什么没走通。
      log.info("受控后端安装失败（{}），降级 PackageInstaller", output.note);
      context.reportProgress("受控安装失败（" + output.note + "），改用应用内安装器…");
      return installViaPackageInstallerSession(apk,
          "受控后端失败原因：" + output.note + "\n" + output.combined());
    }

    if (preferShizuku) {
      ShizukuInstallOutcome outcome = installViaShizuku(apk);
      if (outcome.handled) {
        return outcome.success
            ? ok("安装成功（Shizuku 静默安装）。\nAPK: " + apk.getName())
            : error("Shizuku 安装失败: " + outcome.message);
      }
      // Shizuku 不可用 → 明确告知将回退，而不是静默切换
      log.info("Shizuku 不可用（{}），回退到系统安装器", outcome.message);
    }

    // 无执行作用域的兜底路径也统一走会话式安装（比裸 Intent 多了结果回调）。
    return installViaPackageInstallerSession(apk, null);
  }

  /**
   * 应用内 PackageInstaller 会话式安装（降级路径）。
   *
   * <p>与 [installViaSystemInstaller]（裸 ACTION_VIEW Intent，无结果反馈）的差别：
   * 这里用系统 {@link android.content.pm.PackageInstaller} API 提交会话，并注册
   * 运行时广播接收结果——系统会先回 {@code STATUS_PENDING_USER_ACTION}（携带确认
   * Intent，必须由我们 startActivity 才会弹安装确认界面），用户确认后回
   * SUCCESS/FAILURE。**没有接收者时 PENDING_USER_ACTION 无人处理，会话永久
   * pending、安装永不发生**（审查发现，2026-12-12）。
   *
   * <p><b>安装权限</b>：Android 8+ 需要用户授予「安装未知应用」。未授予时不装死等——
   * 拉起 {@code ACTION_MANAGE_UNKNOWN_APP_SOURCES} 设置页请求授权，结果里说明
   * 「用户授权后重试」。
   *
   * @param failReason 第一条路径（受控 pm install）的失败原因；null 表示直接走本路径
   */
  private ToolResult installViaPackageInstallerSession(File apk, String failReason) {
    // 权限检查：没授权先引导授权，不盲目提交会话（提交也会被系统拒）。
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
        && !appContext.getPackageManager().canRequestPackageInstalls()) {
      try {
        android.content.Intent settings =
            new android.content.Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                android.net.Uri.parse("package:" + appContext.getPackageName()));
        settings.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        appContext.startActivity(settings);
        return ok("缺少「安装未知应用」授权，已打开系统设置页。\n"
            + "请授予本应用安装权限后重新运行 install_apk。\n"
            + (failReason == null ? "" : failReason + "\n")
            + "APK: " + apk.getName());
      } catch (RuntimeException e) {
        return error("缺少安装权限且无法打开授权页: " + e.getMessage());
      }
    }
    if (apk.length() <= 0L) {
      return error("APK 文件为空: " + apk.getName());
    }

    final String action = "dev.acs.ide.INSTALL_RESULT." + System.nanoTime();
    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<String> outcome = new AtomicReference<>();
    final android.content.BroadcastReceiver receiver =
        new android.content.BroadcastReceiver() {
          @Override
          public void onReceive(android.content.Context context, android.content.Intent intent) {
            int status = intent.getIntExtra(
                android.content.pm.PackageInstaller.EXTRA_STATUS,
                android.content.pm.PackageInstaller.STATUS_FAILURE);
            if (status == android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION) {
              // 系统把确认 Intent 交给我们：必须 startActivity 才会弹安装界面。
              android.content.Intent confirm =
                  intent.getParcelableExtra(android.content.Intent.EXTRA_INTENT);
              if (confirm != null) {
                confirm.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                  context.startActivity(confirm);
                } catch (RuntimeException e) {
                  outcome.set("无法打开系统安装确认界面: " + e.getMessage());
                  latch.countDown();
                }
              } else {
                // PENDING_USER_ACTION 却拿不到确认 Intent：直接报错终止，
                // 否则 latch 永不倒数、白等 2 分钟超时。
                outcome.set("STATUS_PENDING_USER_ACTION 但未携带确认 Intent（extras="
                    + intent.getExtras() + "）");
                latch.countDown();
              }
              return; // 等 SUCCESS/FAILURE 的下一次广播
            }
            String message = intent.getStringExtra(
                android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE);
            // extras 一并打出来：曾靠它发现 immutable PendingIntent 收到的广播
            // extras=null（status 读到的是接收器默认值），别再踩（2026-12-12）。
            android.util.Log.w("InstallApkTool",
                "install broadcast: status=" + status + " message=" + message
                    + " extras=" + intent.getExtras());
            outcome.set(
                status == android.content.pm.PackageInstaller.STATUS_SUCCESS
                    ? "SUCCESS"
                    : "FAILURE: " + (message == null ? ("status=" + status) : message));
            latch.countDown();
          }
        };
    // RECEIVER_NOT_EXPORTED：targetSdk 28 上用旗标注册即可；旧版本忽略旗标也兼容。
    android.content.IntentFilter filter = new android.content.IntentFilter(action);
    try {
      if (android.os.Build.VERSION.SDK_INT >= 33) {
        appContext.registerReceiver(
            receiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED);
      } else {
        appContext.registerReceiver(receiver, filter);
      }
    } catch (RuntimeException e) {
      return error("无法注册安装结果接收器: " + e.getMessage());
    }

    try {
      android.content.pm.PackageInstaller installer =
          appContext.getPackageManager().getPackageInstaller();
      android.content.pm.PackageInstaller.SessionParams params =
          new android.content.pm.PackageInstaller.SessionParams(
              android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
      // 共享存储（/storage/emulated/0/...）是 FUSE 挂载，SELinux 不允许 system_server
      // 读 fuse 上下文的文件——从那里直接 openWrite 会让 session 以
      // STATUS_FAILURE(status=1) 失败且无消息（PJA110 实测，2026-12-12；
      // root pm install 复现："System server has no access to read file context
      // u:object_r:fuse:s0"）。先复制到应用私有 cacheDir 再写 session。
      java.io.File staged = new java.io.File(appContext.getCacheDir(),
          "install-staged-" + System.nanoTime() + ".apk");
      try {
        try (java.io.InputStream in = new java.io.FileInputStream(apk);
            java.io.OutputStream out = new java.io.FileOutputStream(staged)) {
          byte[] buffer = new byte[8192];
          int read;
          while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
          }
        }
        int sessionId = installer.createSession(params);
        try (android.content.pm.PackageInstaller.Session session = installer.openSession(sessionId)) {
          long stagedLen = staged.length();
          try (java.io.OutputStream out = session.openWrite(apk.getName(), 0, stagedLen);
              java.io.InputStream in = new java.io.FileInputStream(staged)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
              out.write(buffer, 0, read);
            }
            session.fsync(out);
          }
          // FLAG_MUTABLE 是硬性要求：PackageInstaller 的状态广播由系统在发送时
          // 填入 EXTRA_STATUS / EXTRA_INTENT 等 extras——FLAG_IMMUTABLE 会阻止填充，
          // 收到的广播 extras=null：STATUS_PENDING_USER_ACTION 读成默认 STATUS_FAILURE，
          // 确认 Intent 也拿不到，安装确认界面永远弹不出来（PJA110 实测定案，2026-12-12：
          // 同一份 APK，仅改此旗标即从「37ms 假失败、无弹窗」变为「弹确认→成功安装」）。
          // setPackage 已限定广播只回到本应用，mutable 不扩大接收面。
          android.app.PendingIntent pi =
              android.app.PendingIntent.getBroadcast(
                  appContext,
                  sessionId,
                  new android.content.Intent(action).setPackage(appContext.getPackageName()),
                  android.app.PendingIntent.FLAG_UPDATE_CURRENT
                      | android.app.PendingIntent.FLAG_MUTABLE);
          session.commit(pi.getIntentSender());
        }
        // 等结果：PENDING_USER_ACTION（弹确认）→ 用户操作 → SUCCESS/FAILURE。
        // 用户在系统确认界面停留时间不定，INSTALL_TIMEOUT_MS（2 分钟）覆盖正常操作；
        // 超时不判失败——会话仍在系统侧，如实报告「等待用户确认超时」。
        long commitAt = System.currentTimeMillis();
        if (latch.await(INSTALL_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
          String result = outcome.get();
          if ("SUCCESS".equals(result)) {
            return ok("已通过系统安装器安装完成。\n" + (failReason == null ? "" : failReason + "\n")
                + "APK: " + apk.getName());
          }
          // ColorOS 假拒绝：安装确认后系统还会弹「安装完成」页（com.oplus.appdetail
          // InstallFinishActivity），那页上的取消/返回会让系统对同一 session 补发
          // INSTALL_FAILED_ABORTED: User rejected permissions——但包已装上。
          // PJA110 实测 2026-12-12：lastUpdateTime=21:49:32 安装成功，21:49:34 才收到
          // ABORTED。失败广播先查目标包更新时间，晚于 commit 即判成功。
          if (looksInstalledSince(apk, commitAt)) {
            return ok("系统报告「用户拒绝」，但目标包在安装期间已更新——实际已装上。\n"
                + "（OPPO 安装完成页上的取消会补发假拒绝广播）\n"
                + (failReason == null ? "" : failReason + "\n")
                + "APK: " + apk.getName());
          }
          return error("系统安装器安装失败: " + result
              + (failReason == null ? "" : "\n首次失败原因: " + failReason));
        }
        return ok("安装已提交，系统确认界面已弹出，等待用户操作超时（2 分钟）。\n"
            + "用户确认后安装自动完成；请稍后验证。\n"
            + (failReason == null ? "" : failReason + "\n")
            + "APK: " + apk.getName());
      } finally {
        staged.delete();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return error("安装等待被中断");
    } catch (Exception e) {
      return error("PackageInstaller 安装失败: " + e.getMessage()
          + (failReason == null ? "" : "\n首次失败原因: " + failReason));
    } finally {
      try {
        appContext.unregisterReceiver(receiver);
      } catch (RuntimeException ignored) {
        // 未注册成功或已注销；忽略。
      }
    }
  }

  /**
   * 目标包是否在给定时间点之后被更新过。
   *
   * <p>用于甄别 ColorOS 的「假拒绝」：安装成功后完成页上的取消会让系统补发
   * INSTALL_FAILED_ABORTED，此时用包的 lastUpdateTime 兜底判断真实结果。
   *
   * <p>读不到包名（非 APK 解析失败等场景）时保守返回 false，交由错误路径处理。
   */
  private boolean looksInstalledSince(File apk, long sinceMs) {
    try {
      android.content.pm.PackageInfo info =
          appContext.getPackageManager()
              .getPackageArchiveInfo(apk.getAbsolutePath(), 0);
      if (info == null || info.packageName == null) {
        return false;
      }
      android.content.pm.PackageInfo installed =
          appContext.getPackageManager()
              .getPackageInfo(info.packageName, 0);
      return installed.lastUpdateTime >= sinceMs - 5_000L;
    } catch (Exception e) {
      // NameNotFoundException（目标包未装）与运行时异常统一视为「未装上」。
      log.debug("查询目标包更新时间失败，跳过假拒绝甄别", e);
      return false;
    }
  }

  /**
   * 核验 APK 是否为最近一次构建的产物。
   *
   * <p>构建服务不可用时（如未打开项目）不阻断——此时也无从判断，交由安装本身报错。
   */
  private ApkFreshnessCheck.Result checkFreshness(File apk) {
    BuildService service = lookupBuildService();
    if (service == null) {
      return ApkFreshnessCheck.Result.ok();
    }
    BuildOutcome outcome;
    try {
      outcome = service.getLastBuildOutcome();
    } catch (RuntimeException e) {
      log.debug("读取构建结果失败，跳过产物核验", e);
      return ApkFreshnessCheck.Result.ok();
    }
    if (outcome == null) {
      log.info("产物核验：无构建记录，放行 {}", apk.getName());
      return ApkFreshnessCheck.Result.ok();
    }
    ApkFreshnessCheck.Result result =
        ApkFreshnessCheck.check(
            apk.lastModified(), outcome.getSuccessful(), outcome.getStartedAtMs());
    log.info(
        "产物核验：apkModified={} buildOk={} buildStartedAt={} installable={}",
        apk.lastModified(),
        outcome.getSuccessful(),
        outcome.getStartedAtMs(),
        result.isInstallable());
    return result;
  }

  private static BuildService lookupBuildService() {
    try {
      return com.tom.rv2ide.lookup.Lookup.getDefault()
          .lookup(BuildService.KEY_BUILD_SERVICE);
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** Shizuku 静默安装的结果。 */
  private static final class ShizukuInstallOutcome {
    /** 是否已由 Shizuku 路径处理（无论成败）。false 表示 Shizuku 不可用，需要回退。 */
    final boolean handled;
    final boolean success;
    final String message;

    ShizukuInstallOutcome(boolean handled, boolean success, String message) {
      this.handled = handled;
      this.success = success;
      this.message = message == null ? "" : message;
    }

    static ShizukuInstallOutcome unavailable(String reason) {
      return new ShizukuInstallOutcome(false, false, reason);
    }
  }

  private ShizukuInstallOutcome installViaShizuku(File apk) {
    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<ShizukuInstallOutcome> result = new AtomicReference<>();

    try {
      SilentInstaller.install(
          apk,
          new SilentInstaller.InstallCallback() {
            @Override
            public void onPermissionDenied() {
              // 权限被拒：Shizuku 存在但未授权，应回退而不是报错终止
              result.set(ShizukuInstallOutcome.unavailable("Shizuku 权限未授予"));
              latch.countDown();
            }

            @Override
            public void onSuccess(int status, String message) {
              result.set(new ShizukuInstallOutcome(true, true, message));
              latch.countDown();
            }

            @Override
            public void onFailure(int status, String message, Throwable tr) {
              result.set(new ShizukuInstallOutcome(true, false, message));
              latch.countDown();
            }
          });
    } catch (RuntimeException | LinkageError e) {
      // 类缺失或运行时异常都视为不可用，走回退路径
      return ShizukuInstallOutcome.unavailable(
          e.getClass().getSimpleName() + ": " + e.getMessage());
    }

    try {
      if (!latch.await(INSTALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
        return new ShizukuInstallOutcome(true, false, "安装超时");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new ShizukuInstallOutcome(true, false, "安装被中断");
    }
    ShizukuInstallOutcome outcome = result.get();
    return outcome == null ? new ShizukuInstallOutcome(true, false, "未收到安装回调") : outcome;
  }

  /**
   * 回退路径：打开系统安装器（裸 ACTION_VIEW Intent）。
   *
   * <p><b>已无调用点</b>（审查发现死代码）：降级路径统一走
   * [installViaPackageInstallerSession]（有结果回调）。保留方法注释作历史说明，
   * 方法体删除——将来需要 Miui 兼容路径时再按此思路恢复。
   */
}
