/*
 * This file is part of AndroidCodeStudio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent.mcp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import com.tom.rv2ide.resources.R;
import java.text.Normalizer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 外部 MCP 危险调用的手机侧确认：弹状态栏通知，等用户点「允许 / 拒绝」。
 *
 * <p><b>为什么用通知而不是 Activity 弹窗</b>：MCP 服务可能在没有前台界面的时刻被调用
 * （应用在后台），Android 10 起后台启动 Activity 受限；通知 + 广播是系统允许的
 * 可靠路径。用户点通知的按钮会广播到 {@link McpConfirmReceiver}，唤醒等待中的调用线程。
 *
 * <p><b>超时即拒绝</b>：{@link #await} 在超时（默认 60 秒）内没拿到答复就返回 false——
 * 宁可让外部调用失败，也不无限挂着线程或默认放行。
 *
 * <p><b>展示与执行一致</b>：通知里的工具名与参数先做 NFKC 归一化并剔除零宽/双向控制字符
 * （与 {@code ToolArgsCleaner.clean} 对执行参数的处理对齐，避免「显示一套、执行另一套」）；
 * 参数超过 {@link #MAX_ARGS_CHARS} 时无法完整展示，直接按拒绝处理（fail-closed），
 * 不发一份会误导用户的通知。参数展示不截断——截断会给攻击者「用长填充隐藏危险字段」的空间。
 *
 * <p><b>已知限制</b>：Android 13+ 应用默认无通知权限（本应用 targetSdk 28，首次发通知时
 * 系统可能弹权限请求）；用户拒绝权限时通知不可见，确认将超时并按拒绝处理。
 * 具备通知使用权（NotificationListenerService）或无障碍权限的应用理论上可代替点击
 * 该通知按钮，因此此通知确认不等价于生物识别级确认。
 */
public final class McpConfirmPrompt {

  private static final String CHANNEL_ID = "mcp_server_confirm";
  private static final long DEFAULT_TIMEOUT_MS = 60_000L;
  private static final int NOTIFICATION_ID_BASE = 7300;
  /** 通知中可完整展示的参数上限（字符）；超过即 fail-closed 拒绝。 */
  private static final int MAX_ARGS_CHARS = 8000;

  private static final AtomicInteger nextId = new AtomicInteger(NOTIFICATION_ID_BASE);
  private static final Map<Integer, Pending> pending = new ConcurrentHashMap<>();

  private McpConfirmPrompt() {}

  /**
   * 归一化用于展示的文本：NFKC + 移除零宽字符与 bidi 控制符。
   *
   * <p>与工具参数的执行路径（{@code ToolArgsCleaner.clean} 的 NFKC + 去零宽）对齐，
   * 防止全角字符/不可见字符让用户看到的和实际执行的不是同一份参数。
   */
  static String sanitizeForDisplay(String value) {
    if (value == null) {
      return "";
    }
    String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
    StringBuilder out = new StringBuilder(normalized.length());
    for (int i = 0; i < normalized.length(); i++) {
      char c = normalized.charAt(i);
      if (c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\uFEFF'
          || c == '\u2060' || c == '\u180E') {
        continue;
      }
      if ((c >= '\u202A' && c <= '\u202E') || (c >= '\u2066' && c <= '\u2069')) {
        continue;
      }
      out.append(c);
    }
    return out.toString();
  }

  private static final class Pending {
    final CountDownLatch latch = new CountDownLatch(1);
    volatile boolean allowed;
  }

  /** 广播回来时调用（{@link McpConfirmReceiver#onReceive}）。 */
  static void resolve(int id, boolean allow) {
    Pending entry = pending.get(id);
    if (entry == null) {
      return;
    }
    entry.allowed = allow;
    entry.latch.countDown();
  }

  public static boolean await(Context context, String toolName, String arguments) {
    return await(context, toolName, arguments, DEFAULT_TIMEOUT_MS);
  }

  /**
   * 弹确认通知并阻塞等待用户的允许/拒绝。
   *
   * @return true 仅在用户明确点「允许」时返回；拒绝、超时、通知不可用都返回 false
   */
  public static boolean await(Context context, String toolName, String arguments, long timeoutMs) {
    if (context == null) {
      return false;
    }
    Context app = context.getApplicationContext();
    NotificationManager manager =
        (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
    if (manager == null) {
      return false;
    }

    String safeTool = sanitizeForDisplay(toolName).trim();
    String safeArgs = sanitizeForDisplay(arguments == null ? "{}" : arguments);
    if (safeArgs.length() > MAX_ARGS_CHARS) {
      // 参数过长，通知里无法完整展示 → 拒绝而不是发一份会截断误导的确认请求。
      return false;
    }

    int id = nextId.incrementAndGet();
    Pending entry = new Pending();
    pending.put(id, entry);
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        NotificationChannel channel =
            new NotificationChannel(
                CHANNEL_ID,
                app.getString(R.string.ai_agent_mcp_confirm_channel),
                NotificationManager.IMPORTANCE_HIGH);
        manager.createNotificationChannel(channel);
      }

      Intent allowIntent =
          new Intent(app, McpConfirmReceiver.class)
              .setAction(McpConfirmReceiver.ACTION)
              .putExtra(McpConfirmReceiver.EXTRA_ID, id)
              .putExtra(McpConfirmReceiver.EXTRA_ALLOW, true);
      Intent denyIntent =
          new Intent(app, McpConfirmReceiver.class)
              .setAction(McpConfirmReceiver.ACTION)
              .putExtra(McpConfirmReceiver.EXTRA_ID, id)
              .putExtra(McpConfirmReceiver.EXTRA_ALLOW, false);
      int flags =
          PendingIntent.FLAG_UPDATE_CURRENT
              | PendingIntent.FLAG_IMMUTABLE
              | PendingIntent.FLAG_ONE_SHOT;
      PendingIntent allowPi = PendingIntent.getBroadcast(app, id * 2, allowIntent, flags);
      PendingIntent denyPi = PendingIntent.getBroadcast(app, id * 2 + 1, denyIntent, flags);

      String title = app.getString(R.string.ai_agent_mcp_confirm_title, safeTool);
      String text = app.getString(R.string.ai_agent_mcp_confirm_text, safeTool, safeArgs);

      Notification.Builder builder =
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
              ? new Notification.Builder(app, CHANNEL_ID)
              : new Notification.Builder(app);
      builder
          .setSmallIcon(android.R.drawable.stat_sys_warning)
          .setContentTitle(title)
          .setContentText(text)
          .setStyle(new Notification.BigTextStyle().bigText(text))
          .setAutoCancel(true)
          .addAction(
              new Notification.Action.Builder(
                      Icon.createWithResource(app, android.R.drawable.checkbox_on_background),
                      app.getString(R.string.ai_agent_mcp_confirm_allow),
                      allowPi)
                  .build())
          .addAction(
              new Notification.Action.Builder(
                      Icon.createWithResource(app, android.R.drawable.ic_menu_close_clear_cancel),
                      app.getString(R.string.ai_agent_mcp_confirm_deny),
                      denyPi)
                  .build());
      manager.notify(id, builder.build());

      boolean done = entry.latch.await(timeoutMs, TimeUnit.MILLISECONDS);
      return done && entry.allowed;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    } catch (RuntimeException e) {
      // 通知权限被拒 / 厂商通知策略异常：按拒绝处理，绝不能因此默认放行。
      return false;
    } finally {
      pending.remove(id);
      try {
        manager.cancel(id);
      } catch (RuntimeException ignored) {
      }
    }
  }
}
