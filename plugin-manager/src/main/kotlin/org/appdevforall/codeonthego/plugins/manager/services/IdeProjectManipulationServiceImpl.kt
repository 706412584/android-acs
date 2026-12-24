package org.appdevforall.codeonthego.plugins.manager.services

import org.appdevforall.codeonthego.plugins.PluginPermission
import org.appdevforall.codeonthego.plugins.services.IdeProjectManipulationService
import org.slf4j.LoggerFactory
import java.io.File

/**
 * 01 P1：`IdeProjectManipulationService` 的宿主实现。
 *
 * <p>每个插件拿到按自身权限与编辑器当前打开项目构造的实例；三个方法都要求
 * [PluginPermission.PROJECT_STRUCTURE]，缺少权限抛 [SecurityException]（与其它宿主服务一致）。
 * 没有打开项目、路径越界或输入非法时返回 false 并记日志，不修改任何文件。
 */
class IdeProjectManipulationServiceImpl(
  private val pluginId: String,
  private val permissions: Set<PluginPermission>,
  private val projectRootProvider: () -> File?,
) : IdeProjectManipulationService {
  companion object {
    private val log = LoggerFactory.getLogger(IdeProjectManipulationServiceImpl::class.java)
  }

  private fun ensurePermission() {
    if (!permissions.contains(PluginPermission.PROJECT_STRUCTURE)) {
      throw SecurityException(
        "Plugin $pluginId does not have required permission: ${PluginPermission.PROJECT_STRUCTURE.name}",
      )
    }
  }

  private fun withProjectRoot(
    operation: String,
    block: (File) -> Boolean,
  ): Boolean {
    ensurePermission()
    val root = projectRootProvider()
    if (root == null || !root.isDirectory) {
      log.warn("Plugin $pluginId cannot $operation: no project is open")
      return false
    }
    val done = block(root)
    if (!done) log.warn("Plugin $pluginId failed to $operation in ${root.absolutePath}")
    return done
  }

  override fun addDependency(
    dependencyString: String,
    buildFilePath: String,
  ): Boolean =
    withProjectRoot("add dependency to $buildFilePath") { root ->
      ProjectManipulationFiles.addDependency(root, dependencyString, buildFilePath)
    }

  override fun addStringResource(
    name: String,
    value: String,
  ): Boolean =
    withProjectRoot("add string resource $name") { root ->
      ProjectManipulationFiles.addStringResource(root, name, value)
    }

  override fun deleteFile(path: String): Boolean = withProjectRoot("delete $path") { root -> ProjectManipulationFiles.deleteFile(root, path) }
}
