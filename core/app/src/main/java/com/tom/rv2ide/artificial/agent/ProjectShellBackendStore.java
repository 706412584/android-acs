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

package com.tom.rv2ide.artificial.agent;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.IOException;

/**
 * 项目级默认 shell 后端绑定：按规范化后的项目路径持久化在 {@code ai_agent_tools} 偏好里。
 *
 * <p>未设置时 {@link #get(Context, String)} 返回 null，由调用方回退到全局默认后端。
 * 路径规范化优先用 {@link File#getCanonicalPath()}，失败时退回去尾分隔符的原始路径。
 */
public final class ProjectShellBackendStore {

  /** 与 {@link AgentToolSettings} 共用偏好文件。 */
  static final String PREFS_NAME = "ai_agent_tools";

  /** 项目级后端键前缀，完整键为 {@code project_shell_backend:<canonicalPath>}。 */
  static final String KEY_PREFIX = "project_shell_backend:";

  private ProjectShellBackendStore() {}

  /** 读取项目绑定后端 id；未设置、路径空白或上下文为空时返回 null。 */
  public static String get(Context context, String projectPath) {
    if (context == null) {
      return null;
    }
    return get(prefs(context), projectPath);
  }

  /** 写入项目绑定后端 id；路径或后端 id 空白时忽略。 */
  public static void set(Context context, String projectPath, String backendId) {
    if (context == null) {
      return;
    }
    set(prefs(context), projectPath, backendId);
  }

  /** 清除项目绑定后端；路径空白时忽略。 */
  public static void clear(Context context, String projectPath) {
    if (context == null) {
      return;
    }
    clear(prefs(context), projectPath);
  }

  static String get(SharedPreferences prefs, String projectPath) {
    if (prefs == null) {
      return null;
    }
    String key = keyFor(projectPath);
    if (key == null) {
      return null;
    }
    String value = prefs.getString(key, null);
    return value == null || value.trim().isEmpty() ? null : value;
  }

  static void set(SharedPreferences prefs, String projectPath, String backendId) {
    if (prefs == null || backendId == null || backendId.trim().isEmpty()) {
      return;
    }
    String key = keyFor(projectPath);
    if (key == null) {
      return;
    }
    prefs.edit().putString(key, backendId.trim()).apply();
  }

  static void clear(SharedPreferences prefs, String projectPath) {
    if (prefs == null) {
      return;
    }
    String key = keyFor(projectPath);
    if (key == null) {
      return;
    }
    prefs.edit().remove(key).apply();
  }

  /** 生成规范化路径对应的偏好键；路径为空时返回 null。 */
  static String keyFor(String projectPath) {
    String normalized = normalize(projectPath);
    return normalized == null ? null : KEY_PREFIX + normalized;
  }

  private static String normalize(String projectPath) {
    if (projectPath == null) {
      return null;
    }
    String trimmed = projectPath.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    try {
      return new File(trimmed).getCanonicalPath();
    } catch (IOException | RuntimeException e) {
      while (trimmed.length() > 1 && (trimmed.endsWith("/") || trimmed.endsWith("\\"))) {
        trimmed = trimmed.substring(0, trimmed.length() - 1);
      }
      return trimmed;
    }
  }

  private static SharedPreferences prefs(Context context) {
    Context app = context.getApplicationContext();
    Context target = app == null ? context : app;
    return target.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
