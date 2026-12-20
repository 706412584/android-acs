

package org.appdevforall.codeonthego.plugins.manager.services

import android.app.Activity
import android.content.Intent
import android.os.Looper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.appdevforall.codeonthego.plugins.manager.core.PluginManager
import org.appdevforall.codeonthego.plugins.manager.ui.PluginEditorTabHost
import org.appdevforall.codeonthego.plugins.manager.ui.PluginToolbarHost
import org.appdevforall.codeonthego.plugins.services.IdeUIService

/**
 * Implementation of IdeUIService that provides access to Code On the Go's UI context
 * for plugins that need to show dialogs or perform UI operations.
 */
class IdeUIServiceImpl(
	private val activityProvider: PluginManager.ActivityProvider?,
) : IdeUIService {
	override fun getCurrentActivity(): Activity? =
		try {
			activityProvider?.getCurrentActivity()
		} catch (e: Exception) {
			null
		}

	override fun isUIAvailable(): Boolean = getCurrentActivity() != null

	override fun openPluginScreen(
		pluginId: String,
		fragmentClassName: String,
		title: String?,
	): Boolean {
		val activity = getCurrentActivity() ?: return false
		val intent =
			Intent(IdeUIService.ACTION_OPEN_PLUGIN_SCREEN).apply {
				setPackage(activity.packageName)
				putExtra(IdeUIService.EXTRA_PLUGIN_ID, pluginId)
				putExtra(IdeUIService.EXTRA_FRAGMENT_CLASS_NAME, fragmentClassName)
				putExtra(IdeUIService.EXTRA_TITLE, title)
			}
		return runCatching {
			activity.startActivity(intent)
			true
		}.getOrDefault(false)
	}

	override fun openEditorTab(
		pluginId: String,
		fragmentClassName: String,
		title: String,
		tabId: String?,
		file: File?,
	): Boolean {
		val activity = getCurrentActivity() ?: return false
		val host = activity as? PluginEditorTabHost ?: return false
		if (Looper.myLooper() == Looper.getMainLooper()) {
			return host.openPluginTab(pluginId, fragmentClassName, title, tabId, file)
		}
		val latch = CountDownLatch(1)
		val result = AtomicBoolean(false)
		activity.runOnUiThread {
			try {
				result.set(host.openPluginTab(pluginId, fragmentClassName, title, tabId, file))
			} finally {
				latch.countDown()
			}
		}
		return try {
			if (latch.await(2, TimeUnit.SECONDS)) result.get() else false
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			false
		}
	}

	override fun refreshToolbarActions() {
		// Only the editor screen hosts the plugin toolbar. When some other (or no)
		// activity is foreground this is simply a no-op.
		(getCurrentActivity() as? PluginToolbarHost)?.refreshPluginToolbarActions()
	}
}
