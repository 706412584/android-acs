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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/** 项目级 shell 后端存储：路径规范化、读写清除、空白忽略、项目隔离。 */
public class ProjectShellBackendStoreTest {

  @Test
  public void setGetClearRoundTripUsesNormalizedPath() {
    FakePrefs prefs = new FakePrefs();

    assertNull(ProjectShellBackendStore.get(prefs, "/tmp/project"));
    ProjectShellBackendStore.set(prefs, "  /tmp/project/  ", " ubuntu ");
    assertEquals("ubuntu", ProjectShellBackendStore.get(prefs, "/tmp/project"));
    assertEquals(
        "ubuntu",
        prefs.getString(ProjectShellBackendStore.keyFor("/tmp/project"), null));

    ProjectShellBackendStore.clear(prefs, "/tmp/project/");
    assertNull(ProjectShellBackendStore.get(prefs, "/tmp/project"));
  }

  @Test
  public void blankInputsAreIgnored() {
    FakePrefs prefs = new FakePrefs();

    ProjectShellBackendStore.set(prefs, "  ", "ubuntu");
    ProjectShellBackendStore.set(prefs, "/tmp/p", "   ");
    ProjectShellBackendStore.set(prefs, null, "ubuntu");
    assertTrue(prefs.getAll().isEmpty());

    assertNull(ProjectShellBackendStore.get(prefs, ""));
    assertNull(ProjectShellBackendStore.get(prefs, null));
    ProjectShellBackendStore.clear(prefs, null);
    ProjectShellBackendStore.clear(prefs, " ");
  }

  @Test
  public void projectsAreIsolated() {
    FakePrefs prefs = new FakePrefs();

    ProjectShellBackendStore.set(prefs, "/tmp/a", "ubuntu");
    ProjectShellBackendStore.set(prefs, "/tmp/b", "termux");
    assertEquals("ubuntu", ProjectShellBackendStore.get(prefs, "/tmp/a"));
    assertEquals("termux", ProjectShellBackendStore.get(prefs, "/tmp/b"));

    ProjectShellBackendStore.clear(prefs, "/tmp/a");
    assertNull(ProjectShellBackendStore.get(prefs, "/tmp/a"));
    assertEquals("termux", ProjectShellBackendStore.get(prefs, "/tmp/b"));
  }

  /** 内存版 SharedPreferences：只实现本类用到的查询与编辑语义。 */
  private static final class FakePrefs implements SharedPreferences {

    private final Map<String, Object> values = new HashMap<>();

    @Override
    public Map<String, ?> getAll() {
      return new HashMap<>(values);
    }

    @Override
    public String getString(String key, String defValue) {
      Object value = values.get(key);
      return value instanceof String ? (String) value : defValue;
    }

    @Override
    public Set<String> getStringSet(String key, Set<String> defValues) {
      Object value = values.get(key);
      if (!(value instanceof Set)) {
        return defValues;
      }
      @SuppressWarnings("unchecked")
      Set<String> result = (Set<String>) value;
      return result;
    }

    @Override
    public int getInt(String key, int defValue) {
      Object value = values.get(key);
      return value instanceof Integer ? (Integer) value : defValue;
    }

    @Override
    public long getLong(String key, long defValue) {
      Object value = values.get(key);
      return value instanceof Long ? (Long) value : defValue;
    }

    @Override
    public float getFloat(String key, float defValue) {
      Object value = values.get(key);
      return value instanceof Float ? (Float) value : defValue;
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
      Object value = values.get(key);
      return value instanceof Boolean ? (Boolean) value : defValue;
    }

    @Override
    public boolean contains(String key) {
      return values.containsKey(key);
    }

    @Override
    public Editor edit() {
      return new FakeEditor();
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(
        OnSharedPreferenceChangeListener listener) {
      // 单测不关心变更回调。
    }

    @Override
    public void unregisterOnSharedPreferenceChangeListener(
        OnSharedPreferenceChangeListener listener) {
      // 单测不关心变更回调。
    }

    private final class FakeEditor implements Editor {

      private final Map<String, Object> puts = new HashMap<>();
      private final Set<String> removes = new HashSet<>();
      private boolean clear;

      @Override
      public Editor putString(String key, String value) {
        puts.put(key, value);
        return this;
      }

      @Override
      public Editor putStringSet(String key, Set<String> values) {
        puts.put(key, values == null ? null : new HashSet<>(values));
        return this;
      }

      @Override
      public Editor putInt(String key, int value) {
        puts.put(key, value);
        return this;
      }

      @Override
      public Editor putLong(String key, long value) {
        puts.put(key, value);
        return this;
      }

      @Override
      public Editor putFloat(String key, float value) {
        puts.put(key, value);
        return this;
      }

      @Override
      public Editor putBoolean(String key, boolean value) {
        puts.put(key, value);
        return this;
      }

      @Override
      public Editor remove(String key) {
        removes.add(key);
        return this;
      }

      @Override
      public Editor clear() {
        clear = true;
        return this;
      }

      @Override
      public boolean commit() {
        apply();
        return true;
      }

      @Override
      public void apply() {
        if (clear) {
          values.clear();
        }
        for (String key : removes) {
          values.remove(key);
        }
        for (Map.Entry<String, Object> entry : puts.entrySet()) {
          if (entry.getValue() == null) {
            values.remove(entry.getKey());
          } else {
            values.put(entry.getKey(), entry.getValue());
          }
        }
        puts.clear();
        removes.clear();
        clear = false;
      }
    }
  }
}
