package org.appdevforall.codeonthego.plugins.manager.ui

import java.io.File

/**
 * Implemented by the editor Activity so plugin services can open plugin-owned Fragment tabs
 * in the editor tab bar without the plugin-manager module depending on the app module.
 *
 * [tabId] is scoped to [pluginId]; when null the host derives a stable id from [file] or from
 * [fragmentClassName]. [file] associates the tab with an opened file (used for dedup/cache and
 * tab identity) and may be null for non-file plugin tabs.
 */
interface PluginEditorTabHost {
	fun openPluginTab(
		pluginId: String,
		fragmentClassName: String,
		title: String,
		tabId: String?,
		file: File?,
	): Boolean
}
