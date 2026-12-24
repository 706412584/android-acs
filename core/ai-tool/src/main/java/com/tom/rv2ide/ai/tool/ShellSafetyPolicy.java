package com.tom.rv2ide.ai.tool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** 确定性的正向命令语法；只判定明确列出的操作，不尝试证明任意脚本安全。 */
public final class ShellSafetyPolicy {
  public enum Tier { DIAGNOSTIC, CONFIRM_ONCE, DENY }

  public static final class Decision {
    public final Tier tier;
    public final String reason;
    public final String command;
    Decision(Tier tier, String reason, String command) {
      this.tier = tier;
      this.reason = reason;
      this.command = command;
    }
  }

  private static final Pattern ELEVATION = Pattern.compile(
      "(?i)(?<![a-z0-9_])(?:su|sudo|doas|rish|adb|frida(?:-server|-ps)?|frida_hook|"
          + "setenforce|reboot|poweroff|shutdown|fastboot|mkfs(?:\\.[a-z0-9]+)?|"
          + "system_server|zygote(?:64)?)(?![a-z0-9_])");
  private static final Pattern DESTRUCTIVE = Pattern.compile(
      "(?is)(?:\\b(?:dd|flash_image|mount|umount|insmod|rmmod|magiskpolicy|supolicy|chcon)\\b"
          + "|\\b(?:kill|killall|pkill)\\b[^\\n;]*(?:\\b1\\b|init|system_server|zygote)"
          + "|\\b(?:rm|chmod|chown|truncate|tee)\\b[^\\n;]*(?:/system|/vendor|/product|/apex|/dev/|/proc/|/sys/|/data/adb)"
          + "|(?:>|open\\s*\\()[^\\n;]*(?:/dev/block|/sys/fs/selinux|/sys/kernel))");
  private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+");

  // 影子屏（vscreen）的固定产物路径/启动命令。由 VdController 生成、参数受校验，
  // 不是模型可自由组合的 shell 片段；只在这里按精确形状放行，避免放开管道/后台语法。
  private static final String VD_JAR = "/data/local/tmp/acs-vd.jar";
  private static final String VD_LOG = "/data/local/tmp/acs-vd.log";
  private static final String VD_STOP = "/data/local/tmp/acs-vd.stop";
  private static final String VD_SHOT_REQ = "/data/local/tmp/acs-vd.shot";
  public static final java.util.Set<String> SU_CANDIDATES =
      java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(Arrays.asList(
          "/sbin/su", "/system/bin/su", "/system/xbin/su", "/debug_ramdisk/su",
          "/data/adb/magisk/su")));
  private static final String VD_JAR_SHA_ENV = "ACS_VD_JAR_SHA256";
  private static final Pattern VD_LAUNCH = Pattern.compile(
      "^CLASSPATH=" + Pattern.quote(VD_JAR) + " " + VD_JAR_SHA_ENV + "=([0-9a-f]{64})"
          + " setsid app_process / com\\.tom\\.rv2ide\\.vd\\.VdMain "
          + "(\\d{1,5}) (\\d{1,5}) (\\d{1,5}) \"([^\"\\r\\n]+)\" " + Pattern.quote(VD_SHOT_REQ)
          + " > " + Pattern.quote(VD_LOG) + " 2>&1 < /dev/null &$");
  private static final java.util.Set<String> INPUT_KEYCODES =
      java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(Arrays.asList(
          "3", "4", "19", "20", "21", "22", "23", "24", "25", "61", "66", "67", "82", "92", "93",
          "111", "112", "122", "123", "164", "187", "224",
          "BACK", "HOME", "APP_SWITCH", "ENTER", "DEL", "FORWARD_DEL", "TAB", "ESCAPE",
          "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT", "DPAD_CENTER", "MOVE_HOME",
          "MOVE_END", "PAGE_UP", "PAGE_DOWN", "VOLUME_UP", "VOLUME_DOWN", "VOLUME_MUTE",
          "WAKEUP")));

  private ShellSafetyPolicy() {}

  public static boolean containsKnownPrivilegedCode(String code) {
    return code != null && (ELEVATION.matcher(code).find() || DESTRUCTIVE.matcher(code).find());
  }

  /** 是否已彻底放开 Shizuku/root 特权后端（仅在 unlimited 模式下生效）。 */
  public static boolean isPrivilegedUnrestricted(ToolSettingsPort settings) {
    return settings != null
        && settings.isPrivilegedUnrestricted()
        && ToolSettingsPort.PERMISSION_UNLIMITED.equals(settings.getPermissionMode());
  }

  public static Decision classify(String command, int uid, ToolSettingsPort settings) {
    if (uid < 0) return deny("无法核实实际执行 UID，拒绝执行。");
    if ((uid == 0 || uid == 2000) && isPrivilegedUnrestricted(settings)) {
      return new Decision(Tier.CONFIRM_ONCE,
          "特权后端已彻底放开：跳过命令白名单与确认（仅校验 UID）。", command);
    }
    Decision vdLaunch = classifyVdLaunch(command, uid, settings);
    if (vdLaunch != null) return vdLaunch;
    Decision suProbe = classifySuProbe(command, uid);
    if (suProbe != null) return suProbe;
    if (containsKnownPrivilegedCode(command)) {
      return deny("包含提权通道、动态注入或系统核心目标；不得改投其他工具执行。");
    }
    if (uid != 0 && uid != 2000 && uid < 10000) return deny("非用户应用执行身份，不开放通用脚本。");
    if (uid != 0 && uid != 2000) {
      return new Decision(Tier.CONFIRM_ONCE,
          "普通脚本及依赖仍可能调用已授权 root。此处不是安全沙箱，必须逐次确认完整内容。", command);
    }
    List<String> args = tokenize(command);
    if (args == null || args.isEmpty()) return deny("特权入口仅接受可完整解析的单条命令；脚本、展开、管道和后台语法均不允许。");
    String executable = args.get(0);
    if (executable.startsWith("/system/bin/")) executable = executable.substring(12);
    if (executable.contains("/")) return deny("未知特权可执行文件，不能通过 -v/--help 将其视为只读。");
    args.set(0, executable);
    boolean read = false;
    boolean modify = false;
    switch (executable) {
      case "id":
        read = args.size() == 1 || (args.size() == 2 && Arrays.asList("-u", "-g", "-G").contains(args.get(1)));
        break;
      case "getprop":
        read = args.size() == 1 || (args.size() == 2 && args.get(1).matches("[A-Za-z0-9_.-]{1,160}"));
        break;
      case "ps":
        read = args.size() == 1 || args.equals(Arrays.asList("ps", "-A"))
            || args.equals(Arrays.asList("ps", "-A", "-o", "PID,PPID,UID,NAME"))
            || args.equals(Arrays.asList("ps", "-A", "-o", "args"));
        break;
      case "pidof":
        read = args.size() == 2 && PACKAGE.matcher(args.get(1)).matches();
        break;
      case "dumpsys":
        read = args.equals(Arrays.asList("dumpsys", "battery"))
            || args.equals(Arrays.asList("dumpsys", "display"))
            || args.equals(Arrays.asList("dumpsys", "window"))
            || args.equals(Arrays.asList("dumpsys", "window", "windows"))
            || args.equals(Arrays.asList("dumpsys", "activity", "activities"))
            || args.equals(Arrays.asList("dumpsys", "SurfaceFlinger"))
            || args.equals(Arrays.asList("dumpsys", "SurfaceFlinger", "--display-id"))
            || args.equals(Arrays.asList("dumpsys", "input_method"))
            || (args.size() == 3 && Arrays.asList("meminfo", "gfxinfo").contains(args.get(1))
                && PACKAGE.matcher(args.get(2)).matches());
        break;
      case "logcat":
        read = boundedLogcat(args);
        break;
      case "cat":
        read = args.size() == 2
            && (Arrays.asList("/proc/uptime", "/proc/meminfo").contains(args.get(1))
                || args.get(1).equals(VD_LOG));
        break;
      case "md5sum":
        read = args.size() == 2 && args.get(1).equals(VD_JAR);
        break;
      case "cp":
        modify = args.size() == 3 && args.get(2).equals(VD_JAR)
            && settings.isVdRunnerSourcePath(args.get(1));
        break;
      case "chmod":
        modify = args.equals(Arrays.asList("chmod", "644", VD_JAR));
        break;
      case "rm":
        modify = args.size() >= 3 && args.get(1).equals("-f") && vdTrashOnly(args);
        break;
      case "touch":
        if (args.size() == 2 && args.get(1).equals(VD_SHOT_REQ)) {
          // 让影子屏 runner 截一帧与 screencap 同属只读诊断：只是触发我们自己的 runner 出图。
          read = true;
        } else if (args.size() == 2 && args.get(1).equals(VD_STOP)) {
          modify = true;
        }
        break;
      case "wm":
        read = args.equals(Arrays.asList("wm", "size")) || args.equals(Arrays.asList("wm", "density"));
        if (args.size() == 5 && args.get(2).equals("-d") && number(args.get(3), 1, 1000)) {
          if (args.get(1).equals("size")) {
            String[] wh = args.get(4).split("x", -1);
            modify = wh.length == 2 && number(wh[0], 100, 8192) && number(wh[1], 100, 8192);
          } else if (args.get(1).equals("density")) {
            modify = number(args.get(4), 40, 1000);
          }
        }
        break;
      case "screencap":
        read = args.size() == 3 && args.get(1).equals("-p")
            && args.get(2).endsWith(".png") && settings.isDeviceArtifactPath(args.get(2));
        break;
      case "uiautomator":
        read = ((args.size() == 3 && args.get(1).equals("dump"))
            || (args.size() == 4 && args.subList(1, 3).equals(Arrays.asList("dump", "--compressed"))))
            && args.get(args.size() - 1).endsWith(".xml")
            && settings.isDeviceArtifactPath(args.get(args.size() - 1));
        break;
      case "pm":
        modify = (args.size() == 3 && args.get(1).equals("clear") && userPackage(args.get(2), settings))
            || (args.size() == 4 && args.subList(1, 3).equals(Arrays.asList("install", "-r"))
                && args.get(3).startsWith("/") && settings.isInstallableUserApk(args.get(3)));
        break;
      case "am":
        if (args.size() == 3 && args.get(1).equals("force-stop")) {
          modify = userPackage(args.get(2), settings);
        } else if ((args.size() == 4 && args.get(1).equals("start") && args.get(2).equals("-n"))
            || (args.size() == 5 && args.subList(1, 4).equals(Arrays.asList("start", "-W", "-n")))) {
          modify = userComponent(args.get(args.size() - 1), settings);
        } else if (args.size() == 8 && args.subList(1, 3).equals(Arrays.asList("start", "--display"))
            && number(args.get(3), 1, 1000) && args.get(4).equals("-f")
            && args.get(5).equals("0x10000000") && args.get(6).equals("-n")) {
          // 影子屏直启：只允许用户应用 + 非物理屏（display id > 0），参数固定为 NEW_TASK。
          modify = userComponent(args.get(7), settings);
        }
        break;
      case "settings":
        if (args.size() == 5 && args.get(1).equals("put") && args.get(2).equals("system")) {
          modify = (args.get(3).equals("screen_brightness") && number(args.get(4), 0, 255))
              || (args.get(3).equals("screen_off_timeout") && number(args.get(4), 15000, 1800000));
        }
        break;
      case "input":
        modify = inputModify(args);
        break;
      default:
        return deny("此特权命令没有受控的参数与目标规则，拒绝执行。");
    }
    if (!read && !modify) return deny("命令参数或目标超出明确允许的范围；拒绝猜测其安全性。");
    args.set(0, "/system/bin/" + executable);
    StringBuilder normalized = new StringBuilder();
    for (String arg : args) {
      if (normalized.length() > 0) normalized.append(' ');
      normalized.append(ReverseToolSupport.quote(arg));
    }
    return new Decision(read ? Tier.DIAGNOSTIC : Tier.CONFIRM_ONCE,
        read ? "限定只读诊断，保留执行审计。" : "将修改设备状态或操作用户应用，必须允许一次。",
        normalized.toString());
  }

  private static boolean userPackage(String value, ToolSettingsPort settings) {
    return PACKAGE.matcher(value).matches() && settings.isUserApplication(value);
  }

  private static boolean userComponent(String component, ToolSettingsPort settings) {
    String[] parts = component.split("/", -1);
    return parts.length == 2 && userPackage(parts[0], settings)
        && parts[1].matches("[A-Za-z0-9_.$]+") && !parts[1].contains("$");
  }

  private static boolean vdTrashOnly(List<String> args) {
    boolean saw = false;
    for (int i = 2; i < args.size(); i++) {
      String arg = args.get(i);
      if (!arg.equals(VD_STOP) && !arg.equals(VD_LOG)) return false;
      saw = true;
    }
    return saw;
  }

  private static boolean inputModify(List<String> args) {
    int offset = 1;
    if (args.size() > 2 && args.get(1).equals("-d")) {
      if (!number(args.get(2), 1, 1000)) return false;
      offset = 3;
    }
    if (args.size() <= offset) return false;
    String action = args.get(offset);
    int count = args.size() - offset;
    if (count == 3 && action.equals("tap")) {
      return number(args.get(offset + 1), 0, 16384) && number(args.get(offset + 2), 0, 16384);
    }
    if (count == 2 && action.equals("keyevent")) {
      String code = args.get(offset + 1);
      if (code.startsWith("KEYCODE_")) {
        code = code.substring("KEYCODE_".length());
      }
      boolean allowed = INPUT_KEYCODES.contains(code);
      // 剪贴板粘贴（279/PASTE）只给影子屏（带 -d）用，不给物理屏新增能力。
      if (offset > 1) {
        allowed = allowed || code.equals("279") || code.equals("PASTE");
      }
      return allowed;
    }
    if (count == 6 && action.equals("swipe")) {
      return number(args.get(offset + 1), 0, 16384) && number(args.get(offset + 2), 0, 16384)
          && number(args.get(offset + 3), 0, 16384) && number(args.get(offset + 4), 0, 16384)
          && number(args.get(offset + 5), 1, 30000);
    }
    return count == 2 && action.equals("text") && args.get(offset + 1).length() <= 1500;
  }

  /**
   * 影子屏固定 launch 命令（或 root 身份下降权到 shell 后的包装形式）。
   *
   * <p>这里必须在 {@link #containsKnownPrivilegedCode} 之前调用：包装形式含 {@code su}，
   * 但整条命令限定为「固定 jar + 固定类名 + 校验过的数字/产物路径」这一种精确形状，
   * 不接受任何自由文本或额外 shell 片段。返回 null 表示不是影子屏 launch，继续走常规规则。
   */
  private static Decision classifyVdLaunch(String command, int uid, ToolSettingsPort settings) {
    if (command == null) return null;
    if (uid == 0) {
      List<String> args = tokenize(command);
      if (args != null && args.size() == 9) {
        String su = args.get(0);
        boolean knownSu = su.equals("su") || SU_CANDIDATES.contains(su);
        if (knownSu && args.get(1).equals("2000") && args.get(2).equals("-g")
            && args.get(3).equals("1015") && args.get(4).equals("-G")
            && args.get(5).equals("1078") && args.get(6).equals("sh")
            && args.get(7).equals("-c")) {
          String inner = args.get(8);
          if (isVdLaunch(inner, settings)
              && command.equals(su + " 2000 -g 1015 -G 1078 sh -c " + quote(inner))) {
            return new Decision(Tier.CONFIRM_ONCE,
                "以 shell(2000) 启动影子屏固定后台 runner；只允许本次执行。", command);
          }
        }
      }
      return null;
    }
    if (uid == 2000 && isVdLaunch(command, settings)) {
      return new Decision(Tier.CONFIRM_ONCE,
          "启动影子屏虚拟显示屏固定后台 runner（内置 jar，参数受校验）；只允许本次执行。", command);
    }
    return null;
  }

  private static boolean isVdLaunch(String command, ToolSettingsPort settings) {
    if (command == null) return false;
    java.util.regex.Matcher m = VD_LAUNCH.matcher(command);
    if (!m.matches()) return false;
    try {
      int width = Integer.parseInt(m.group(2));
      int height = Integer.parseInt(m.group(3));
      int dpi = Integer.parseInt(m.group(4));
      if (width < 100 || width > 8192 || height < 100 || height > 8192 || dpi < 40 || dpi > 1000) {
        return false;
      }
    } catch (NumberFormatException e) {
      return false;
    }
    if (!settings.isVdRunnerDigest(m.group(1))) return false;
    String path = m.group(5);
    // 不直接信任字符串：真正的约束是 settings.isVdArtifactPath（限定在应用自己的 vd 目录与文件名）；
    // 这里只排除引号/空白/常见 shell 元字符（含 Windows 测试路径允许的盘符与反斜杠）。
    return path.matches("[A-Za-z0-9_./\\\\:-]+") && settings.isVdArtifactPath(path);
  }

  private static String quote(String value) {
    return "'" + value.replace("'", "'\\''") + "'";
  }

  /**
   * 影子屏 root 模式下降权前需要找 su 路径：只读 {@code ls} 固定候选列表。
   * 候选路径里天然含字面量 {@code /su}，会提前命中提权黑名单，因此在它之前单独放行。
   */
  private static Decision classifySuProbe(String command, int uid) {
    if ((uid != 0 && uid != 2000) || command == null) return null;
    List<String> args = tokenize(command);
    if (args == null || args.size() < 2 || args.size() > SU_CANDIDATES.size() + 1
        || (!args.get(0).equals("ls") && !args.get(0).equals("/system/bin/ls"))) {
      return null;
    }
    for (int i = 1; i < args.size(); i++) {
      if (!SU_CANDIDATES.contains(args.get(i))) return null;
    }
    StringBuilder normalized = new StringBuilder("'/system/bin/ls'");
    for (int i = 1; i < args.size(); i++) {
      normalized.append(' ').append(quote(args.get(i)));
    }
    return new Decision(Tier.DIAGNOSTIC,
        "只读列出 su 候选路径（固定列表），保留执行审计。", normalized.toString());
  }

  private static boolean boundedLogcat(List<String> args) {
    boolean dump = false;
    boolean bound = false;
    for (int i = 1; i < args.size(); i++) {
      String arg = args.get(i);
      if (arg.equals("-d") && !dump) { dump = true; continue; }
      if (arg.equals("-t") && !bound && i + 1 < args.size()) {
        bound = number(args.get(++i), 1, 2000);
        if (!bound) return false;
      } else if (arg.equals("-b") && i + 1 < args.size()) {
        if (!Arrays.asList("main", "system", "crash", "events").contains(args.get(++i))) return false;
      } else if (arg.equals("-v") && i + 1 < args.size()) {
        if (!Arrays.asList("brief", "threadtime", "time", "raw").contains(args.get(++i))) return false;
      } else if (arg.matches("\\*:[VDIWEFS]")) {
        // 只接受日志等级过滤，生成命令时始终加引号。
      } else if (arg.startsWith("--pid=") && number(arg.substring(6), 1, Integer.MAX_VALUE)) {
        // 精确进程过滤，不支持额外输出文件/清空缓冲参数。
      } else {
        return false;
      }
    }
    return dump && bound;
  }

  private static boolean number(String value, int min, int max) {
    if (!value.matches("[0-9]{1,10}")) return false;
    try { long n = Long.parseLong(value); return n >= min && n <= max; }
    catch (NumberFormatException e) { return false; }
  }

  /** 只解析字面量参数；不执行 shell 展开，最终用规范化后的绝对路径与引号重新构造。 */
  static List<String> tokenize(String command) {
    if (command == null || command.length() > 65536) return null;
    List<String> args = new ArrayList<>();
    StringBuilder token = new StringBuilder();
    char quote = 0;
    boolean started = false;
    for (int i = 0; i < command.length(); i++) {
      char c = command.charAt(i);
      if (c < 32 || c == 127) return null;
      if (c == '\\' && quote == 0 && i + 1 < command.length() && command.charAt(i + 1) == '\'') {
        token.append('\''); i++; started = true; continue;
      }
      if (quote != '\'' && ("\\`$".indexOf(c) >= 0
          || (quote == 0 && ";&|<>(){}*?!#~".indexOf(c) >= 0))) return null;
      if (c == '\'' || c == '"') {
        if (quote == 0) quote = c;
        else if (quote == c) quote = 0;
        else token.append(c);
        started = true;
      } else if (c == ' ' && quote == 0) {
        if (started) { args.add(token.toString()); token.setLength(0); started = false; }
      } else { token.append(c); started = true; }
    }
    if (quote != 0) return null;
    if (started) args.add(token.toString());
    return args;
  }

  private static Decision deny(String reason) { return new Decision(Tier.DENY, reason, ""); }
}
