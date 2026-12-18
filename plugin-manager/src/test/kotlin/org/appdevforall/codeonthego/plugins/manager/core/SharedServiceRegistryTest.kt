package org.appdevforall.codeonthego.plugins.manager.core

import com.google.common.truth.Truth.assertThat
import org.appdevforall.codeonthego.plugins.PluginLifecycleListener
import org.appdevforall.codeonthego.plugins.manager.context.PluginLifecycleDispatcher
import org.appdevforall.codeonthego.plugins.manager.context.SharedServiceRegistry
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 01 P3：跨插件共享服务注册表与生命周期分发。
 *
 * <p>服务按 provider 插件 ID 隔离：插件 A 发布的服务只能由 A 查询/注销，B 不能读取或覆盖；
 * 禁用/卸载时 `removeAll(providerId)` 清理该插件的全部服务。生命周期监听器异常隔离，
 * 卸载清理后不再回调（避免持有已丢弃的插件类加载器）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedServiceRegistryTest {
	private interface EchoService {
		fun echo(value: String): String
	}

	private class EchoImpl(private val prefix: String) : EchoService {
		override fun echo(value: String) = "$prefix:$value"
	}

	@Test
	fun servicesAreScopedByProviderId() {
		val registry = SharedServiceRegistry()
		val a = EchoImpl("a")
		val b = EchoImpl("b")
		registry.register("plugin.a", EchoService::class.java, a)
		registry.register("plugin.b", EchoService::class.java, b)

		assertThat(registry.get("plugin.a", EchoService::class.java)?.echo("x")).isEqualTo("a:x")
		assertThat(registry.get("plugin.b", EchoService::class.java)?.echo("x")).isEqualTo("b:x")
		assertThat(registry.get("plugin.c", EchoService::class.java)).isNull()
		assertThat(registry.providedBy("plugin.a")).containsExactly(EchoService::class.java.name)
	}

	@Test
	fun reRegisterReplacesAndUnregisterOnlyTouchesOwnProvider() {
		val registry = SharedServiceRegistry()
		registry.register("plugin.a", EchoService::class.java, EchoImpl("old"))
		registry.register("plugin.a", EchoService::class.java, EchoImpl("new"))
		registry.register("plugin.b", EchoService::class.java, EchoImpl("b"))

		assertThat(registry.get("plugin.a", EchoService::class.java)?.echo("x")).isEqualTo("new:x")

		registry.unregister("plugin.a", EchoService::class.java)
		assertThat(registry.get("plugin.a", EchoService::class.java)).isNull()
		assertThat(registry.get("plugin.b", EchoService::class.java)?.echo("x")).isEqualTo("b:x")
		assertThat(registry.providedBy("plugin.a")).isEmpty()
	}

	@Test
	fun removeAllDropsEveryServiceOfProviderAndLeavesOthers() {
		val registry = SharedServiceRegistry()
		registry.register("plugin.a", EchoService::class.java, EchoImpl("a"))
		registry.register("plugin.a", StringBuilder::class.java, StringBuilder("x"))
		registry.register("plugin.b", EchoService::class.java, EchoImpl("b"))

		registry.removeAll("plugin.a")

		assertThat(registry.get("plugin.a", EchoService::class.java)).isNull()
		assertThat(registry.get("plugin.a", StringBuilder::class.java)).isNull()
		assertThat(registry.providedBy("plugin.a")).isEmpty()
		assertThat(registry.get("plugin.b", EchoService::class.java)?.echo("x")).isEqualTo("b:x")
	}

	@Test
	fun lifecycleDispatcherIsolatesThrowingListenerAndDropsUnloadedOwners() {
		val dispatcher = PluginLifecycleDispatcher()
		val events = mutableListOf<String>()
		dispatcher.addListener(
			"plugin.bad",
			object : PluginLifecycleListener {
				override fun onPluginActivated(pluginId: String) = throw IllegalStateException("boom")

				override fun onPluginDeactivated(pluginId: String) = throw IllegalStateException("boom")

				override fun onPluginUninstalled(pluginId: String) = throw IllegalStateException("boom")
			},
		)
		dispatcher.addListener(
			"plugin.good",
			object : PluginLifecycleListener {
				override fun onPluginActivated(pluginId: String) {
					events += "activated:$pluginId"
				}

				override fun onPluginDeactivated(pluginId: String) {
					events += "deactivated:$pluginId"
				}

				override fun onPluginUninstalled(pluginId: String) {
					events += "uninstalled:$pluginId"
				}
			},
		)

		dispatcher.notifyActivated("plugin.a")
		dispatcher.removeAllFrom("plugin.good")
		dispatcher.notifyDeactivated("plugin.a")

		assertThat(events).containsExactly("activated:plugin.a")
	}
}
