/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.fragments.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.recyclerview.widget.RecyclerView
import com.github.appintro.SlidePolicy
import com.tom.rv2ide.R
import com.tom.rv2ide.adapters.onboarding.OnboardingPermissionsAdapter
import com.tom.rv2ide.models.OnboardingPermissionItem
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.isAtLeastR

/** @author Akash Yadav */
class PermissionsFragment : OnboardingMultiActionFragment(), SlidePolicy {

  var adapter: OnboardingPermissionsAdapter? = null

  private val storagePermissionRequestLauncher =
      registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        onPermissionsUpdated()
      }

  private val settingsTogglePermissionRequestLauncher =
      registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        onPermissionsUpdated()
      }

  private val permissions by lazy { getRequiredPermissions(requireContext()) }

  companion object {

    @JvmStatic
    fun newInstance(context: Context): PermissionsFragment {
      return PermissionsFragment().apply {
        arguments =
            Bundle().apply {
              putCharSequence(
                  KEY_ONBOARDING_TITLE,
                  context.getString(R.string.onboarding_title_permissions),
              )
              putCharSequence(
                  KEY_ONBOARDING_SUBTITLE,
                  context.getString(R.string.onboarding_subtitle_permissions),
              )
            }
      }
    }

    @JvmStatic
    fun getRequiredPermissions(context: Context): List<OnboardingPermissionItem> {
      val permissions = mutableListOf<OnboardingPermissionItem>()

      permissions.add(
          OnboardingPermissionItem(
              Manifest.permission_group.STORAGE,
              R.string.permission_title_storage,
              R.string.permission_desc_storage,
              isStoragePermissionGranted(context),
          )
      )

      permissions.add(
          OnboardingPermissionItem(
              Manifest.permission.REQUEST_INSTALL_PACKAGES,
              R.string.permission_title_install_packages,
              R.string.permission_desc_install_packages,
              canRequestPackageInstalls(context),
          )
      )

      return permissions
    }

    @JvmStatic
    fun areAllPermissionsGranted(context: Context): Boolean =
        getRequiredPermissions(context).all { it.isGranted }

    @JvmStatic
    fun isStoragePermissionGranted(context: Context): Boolean {
      if (isAtLeastR()) {
        return Environment.isExternalStorageManager()
      }

      return checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) &&
          checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    @JvmStatic
    fun canRequestPackageInstalls(context: Context): Boolean {
      return context.packageManager.canRequestPackageInstalls()
    }

    @JvmStatic
    fun isPermissionGranted(context: Context, permission: String): Boolean {
      return when (permission) {
        Manifest.permission_group.STORAGE -> isStoragePermissionGranted(context)
        Manifest.permission.REQUEST_INSTALL_PACKAGES ->
            context.packageManager.canRequestPackageInstalls()
        else -> checkSelfPermission(context, permission)
      }
    }

    @JvmStatic
    fun checkSelfPermission(context: Context, permission: String): Boolean {
      return ActivityCompat.checkSelfPermission(context, permission) ==
          PackageManager.PERMISSION_GRANTED
    }
  }

  override fun createAdapter(): RecyclerView.Adapter<*> {
    return OnboardingPermissionsAdapter(permissions, this::requestPermission).also {
      this.adapter = it
    }
  }

  private fun onPermissionsUpdated() {
    permissions.forEach { it.isGranted = isPermissionGranted(requireContext(), it.permission) }
    recyclerView?.adapter = createAdapter()
  }

  /**
   * 从系统设置页返回时重新评估权限。
   *
   * <p>「所有文件访问」「安装未知应用」都是跳系统设置页授权。个别 ROM（MIUI/ColorOS
   * 实测报告）上该设置页的返回**不会触发** [settingsTogglePermissionRequestLauncher] 的
   * ActivityResult 回调（设置页可能以 singleTask/New-Task 启动，或 resultCode 时序早于
   * Fragment 的 onActivityResult 分发），导致：
   * <ul>
   *   <li>权限条目上的 ✓ 不刷新（adapter 还是旧状态）；
   *   <li>而 [isPolicyRespected] 读的是同一份快照列表 → next 保持「拒绝翻页」，用户
   *       明明已授权却永远卡在权限页。
   * </ul>
   * onResume 兜底重评一次：即使 launcher 回调缺失，回到本页也会拿到真实授权状态。
   * 重复执行是幂等的（只是重写 isGranted 并重建 adapter）。
   */
  override fun onResume() {
    super.onResume()
    if (view != null) {
      onPermissionsUpdated()
    }
  }

  private fun requestPermission(permission: String) {
    when (permission) {
      Manifest.permission_group.STORAGE -> requestStoragePermission()
      Manifest.permission.REQUEST_INSTALL_PACKAGES ->
          requestSettingsTogglePermission(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
    }
  }

  private fun requestStoragePermission() {
    if (isAtLeastR()) {
      requestSettingsTogglePermission(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
      return
    }

    storagePermissionRequestLauncher.launch(
        arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        )
    )
  }

  private fun requestSettingsTogglePermission(action: String) {
    val intent = Intent(action)
    intent.setData(Uri.fromParts("package", requireContext().packageName, null))
    settingsTogglePermissionRequestLauncher.launch(intent)
  }

  override val isPolicyRespected: Boolean
    get() = permissions.all { it.isGranted }

  override fun onUserIllegallyRequestedNextPage() {
    activity?.flashError(R.string.msg_grant_permissions)
  }
}
