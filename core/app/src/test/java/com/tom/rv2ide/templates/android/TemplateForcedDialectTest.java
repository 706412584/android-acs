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

package com.tom.rv2ide.templates.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.tom.androidcodestudio.project.manager.builder.LanguageType;
import com.tom.rv2ide.templates.TemplateProjectCreator;
import java.util.Collections;
import org.junit.Test;

/**
 * 模板元数据必须如实反映生成器实际写出的语言与 Gradle 方言：
 * <ul>
 *   <li>Flutter / Compose Multiplatform / Ubuntu 服务模板只写 Kotlin 源码 + .kts；</li>
 *   <li>React Native 只写 Kotlin 源码 + Groovy build.gradle；</li>
 *   <li>多语言/可切方言的普通 Android 模板保持 null（用户可选）。</li>
 * </ul>
 * 向导据此锁定开关，AI 的 list_project_templates / create_project 据此拒绝或覆盖请求值。
 */
public class TemplateForcedDialectTest {

  @Test
  public void forcedDialectTemplatesMatchTheirGenerators() {
    assertEquals(Boolean.TRUE, new Flutter().getForcedUseGradleKts());
    assertEquals(Boolean.TRUE, new ComposeMultiplatform().getForcedUseGradleKts());
    assertEquals(Boolean.TRUE, new UbuntuServiceTemplate().getForcedUseGradleKts());
    assertEquals(Boolean.FALSE, new ReactNative().getForcedUseGradleKts());
    assertNull(new EmptyActivity().getForcedUseGradleKts());
    assertNull(new BasicActivity().getForcedUseGradleKts());
    assertNull(new QuickDevelop().getForcedUseGradleKts());
  }

  @Test
  public void singleLanguageTemplatesAdvertiseOnlySupportedLanguage() {
    assertEquals(Collections.singletonList("kotlin"), new Flutter().getSupportedLanguages());
    assertEquals(Collections.singletonList("kotlin"), new ReactNative().getSupportedLanguages());
    assertEquals(Collections.singletonList("kotlin"), new ComposeEmptyActivity().getSupportedLanguages());
    assertEquals(Collections.singletonList("kotlin"), new ComposeMultiplatform().getSupportedLanguages());
    assertEquals(Collections.singletonList("java"), new QuickDevelop().getSupportedLanguages());
  }

  @Test
  public void flutterStillForcesKotlinWhenJavaRequested() {
    assertEquals(
        LanguageType.KOTLIN,
        TemplateProjectCreator.INSTANCE.resolveLanguage(new Flutter(), LanguageType.JAVA));
  }
}
