package org.appdevforall.codeonthego.plugins.manager.services

import org.appdevforall.codeonthego.plugins.services.ModuleContext
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.projects.android.AndroidModule
import java.io.File

/**
 * Host-side resolver that turns a source file path into a flattened [ModuleContext]
 * for plugins.
 *
 * <p>ACS adaptation: 使用 ACS 的 `IWorkspace.findModuleForFile` / `ModuleProject.getCompileClasspaths()`；
 * ACS 不维护 CoGo 的 intermediate classpath / runtime dex 列表，对应字段返回空列表。
 */
internal object ModuleContextResolver {
	fun resolve(filePath: String): ModuleContext? {
		if (filePath.isBlank()) return null

		val file = File(filePath)
		val workspace = IProjectManager.getInstance().getWorkspace() ?: return null
		val module = workspace.findModuleForFile(file, false) ?: return null

		val compileClasspaths = module.getCompileClasspaths().toList()
		val androidModule = module as? AndroidModule
		val variantName = androidModule?.getSelectedVariant()?.name ?: "debug"
		val needsBuild = compileClasspaths.isEmpty()

		return ModuleContext(
			modulePath = module.path,
			variantName = variantName,
			compileClasspaths = compileClasspaths,
			intermediateClasspaths = emptyList(),
			runtimeDexFiles = emptyList(),
			resourceApk = null,
			needsBuild = needsBuild,
		)
	}
}
