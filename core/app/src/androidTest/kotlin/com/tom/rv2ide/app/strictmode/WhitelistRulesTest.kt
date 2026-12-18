/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 *
 *  Ported from CodeOnTheGo (appdevforall/CodeOnTheGo):
 *  app/src/androidTest/kotlin/org/appdevforall/codeonthego/app/strictmode/WhitelistRulesTest.kt
 *
 *  ACS 裁剪：只保留 vendor/框架规则（MIUI / MediaTek / Oplus）；Firebase 与 CoGo 自家
 *  规则（IJdkDistributionProvider / OnboardingActivity）的用例未移植。
 */

package com.tom.rv2ide.app.strictmode

import android.os.strictmode.DiskReadViolation
import android.os.strictmode.DiskWriteViolation
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test cases for all strict mode whitelist rules.
 *
 * @author Akash Yadav
 */
@RunWith(AndroidJUnit4::class)
class WhitelistRulesTest {
  @Test
  fun allow_DiskRead_on_MiuiMultiLangHelperTextViewDraw() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskReadViolation>(
        stackTraceElement("java.io.File", "exists"),
        stackTraceElement("miui.util.font.MultiLangHelper", "initMultiLangInfo"),
        stackTraceElement("miui.util.font.MultiLangHelper", "<clinit>"),
        stackTraceElement("android.graphics.LayoutEngineStubImpl", "drawTextBegin"),
        stackTraceElement("android.widget.TextView", "onDraw"),
    )
  }

  @Test
  fun allow_DiskRead_on_MiuiAccessControllerHaveAccessControlPassword() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskReadViolation>(
        stackTraceElement("java.io.File", "exists"),
        stackTraceElement("com.miui.server.AccessController", "haveAccessControlPassword"),
        stackTraceElement(
            "com.miui.server.SecurityManagerService",
            "haveAccessControlPassword",
        ),
    )
  }

  @Test
  fun allow_DiskRead_on_MtkScnModuleIsGameAppCheck() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskReadViolation>(
        // @formatter:off
        stackTraceElement("java.io.File", "length"),
        stackTraceElement("com.mediatek.scnmodule.ScnModule", "isGameAppFileSize"),
        stackTraceElement("com.mediatek.scnmodule.ScnModule", "isGameApp"),
        stackTraceElement("com.mediatek.scnmodule.ScnModule", "notifyAppisGame"),
        stackTraceElement("com.mediatek.powerhalwrapper.PowerHalWrapper", "amsBoostNotify"),
        // @formatter:on
    )
  }

  @Test
  fun allow_DiskRead_on_MiuiEpFrameworkFactoryIsEnterpriseJarExists() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskReadViolation>(
        // @formatter:off
        stackTraceElement("java.io.File", "exists"),
        stackTraceElement("miui.enterprise.EpFrameworkFactory", "isEnterpriseJarExists"),
        stackTraceElement("miui.enterprise.EpFrameworkFactory", "get"),
        stackTraceElement("miui.enterprise.ApplicationHelperStub\$SingletonHolder", "<clinit>"),
        stackTraceElement("miui.enterprise.ApplicationHelperStub", "getInstance"),
        stackTraceElement("android.app.NotificationManager", "notifyAsUser"),
        // @formatter:on
    )
  }

  @Test
  fun allow_DiskRead_on_MtkBoostFwkIsGameApp() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskReadViolation>(
        // @formatter:off
        stackTraceElement("java.io.File", "exists"),
        stackTraceElement("com.mediatek.boostfwk.utils.Util", "isGameApp"),
        stackTraceElement("com.mediatek.boostfwk.utils.TasksUtil", "isGameAPP"),
        stackTraceElement("com.mediatek.boostfwk.identify.scroll.ScrollIdentify", "checkAppType"),
        stackTraceElement("com.mediatek.boostfwk.identify.scroll.ScrollIdentify", "dispatchScenario"),
        // @formatter:on
    )
  }

  @Test
  fun allow_DiskRead_on_MtkAsyncDrawableCachePutCacheList() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskReadViolation>(
        // @formatter:off
        stackTraceElement("java.io.File", "exists"),
        stackTraceElement("android.app.SharedPreferencesImpl", "writeToFile"),
        stackTraceElement("android.app.SharedPreferencesImpl\$EditorImpl", "commit"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "storeDrawableId"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "putCacheList"),
        stackTraceElement("com.mediatek.res.ResOptExtImpl", "putCacheList"),
        stackTraceElement("android.content.res.ResourcesImpl", "cacheDrawable"),
        // @formatter:on
    )
  }

  @Test
  fun allow_DiskRead_on_MtkAsyncDrawableCachePutCacheList_OsStatVariant() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskReadViolation>(
        // @formatter:off
        stackTraceElement("android.system.Os", "stat"),
        stackTraceElement("android.app.SharedPreferencesImpl", "writeToFile"),
        stackTraceElement("android.app.SharedPreferencesImpl\$EditorImpl", "commit"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "storeDrawableId"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "putCacheList"),
        stackTraceElement("com.mediatek.res.ResOptExtImpl", "putCacheList"),
        stackTraceElement("android.content.res.ResourcesImpl", "cacheDrawable"),
        // @formatter:on
    )
  }

  @Test
  fun allow_DiskWrite_on_MtkAsyncDrawableCachePutCacheList() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskWriteViolation>(
        // @formatter:off
        stackTraceElement("libcore.io.IoBridge", "open"),
        stackTraceElement("java.io.FileOutputStream", "<init>"),
        stackTraceElement("android.app.SharedPreferencesImpl", "createFileOutputStream"),
        stackTraceElement("android.app.SharedPreferencesImpl", "writeToFile"),
        stackTraceElement("android.app.SharedPreferencesImpl\$EditorImpl", "commit"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "storeDrawableId"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "putCacheList"),
        stackTraceElement("com.mediatek.res.ResOptExtImpl", "putCacheList"),
        // @formatter:on
    )
  }

  @Test
  fun allow_DiskWrite_on_MtkAsyncDrawableCache_FileOutputStreamWrite() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskWriteViolation>(
        // @formatter:off
        stackTraceElement("java.io.FileOutputStream", "write"),
        stackTraceElement("com.android.internal.util.FastXmlSerializer", "flushBytes"),
        stackTraceElement("com.android.internal.util.FastXmlSerializer", "flush"),
        stackTraceElement("com.android.internal.util.FastXmlSerializer", "endDocument"),
        stackTraceElement("com.android.internal.util.XmlSerializerWrapper", "endDocument"),
        stackTraceElement("com.android.internal.util.XmlUtils", "writeMapXml"),
        stackTraceElement("android.app.SharedPreferencesImpl", "writeToFile"),
        stackTraceElement("android.app.SharedPreferencesImpl\$EditorImpl", "commit"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "storeDrawableId"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "putCacheList"),
        stackTraceElement("com.mediatek.res.ResOptExtImpl", "putCacheList"),
        // @formatter:on
    )
  }

  @Test
  fun allow_DiskWrite_on_MtkAsyncDrawableCache_FileDelete() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskWriteViolation>(
        // @formatter:off
        stackTraceElement("java.io.UnixFileSystem", "delete"),
        stackTraceElement("java.io.File", "delete"),
        stackTraceElement("android.app.SharedPreferencesImpl", "writeToFile"),
        stackTraceElement("android.app.SharedPreferencesImpl\$EditorImpl", "commit"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "storeDrawableId"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "putCacheList"),
        stackTraceElement("com.mediatek.res.ResOptExtImpl", "putCacheList"),
        // @formatter:on
    )
  }

  @Test
  fun allow_DiskWrite_on_MtkAsyncDrawableCache_OsChmod() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    assertAllowed<DiskWriteViolation>(
        // @formatter:off
        stackTraceElement("android.system.Os", "chmod"),
        stackTraceElement("android.os.FileUtils", "setPermissions"),
        stackTraceElement("android.app.ContextImpl", "setFilePermissionsFromMode"),
        stackTraceElement("android.app.SharedPreferencesImpl", "writeToFile"),
        stackTraceElement("android.app.SharedPreferencesImpl\$EditorImpl", "commit"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "storeDrawableId"),
        stackTraceElement("com.mediatek.res.AsyncDrawableCache", "putCacheList"),
        stackTraceElement("com.mediatek.res.ResOptExtImpl", "putCacheList"),
        // @formatter:on
    )
  }
}
