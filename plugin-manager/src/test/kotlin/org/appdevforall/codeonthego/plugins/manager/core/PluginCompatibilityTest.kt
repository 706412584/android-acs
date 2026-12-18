package org.appdevforall.codeonthego.plugins.manager.core

import com.google.common.truth.Truth.assertThat
import org.appdevforall.codeonthego.plugins.manager.loaders.PluginManifest
import org.junit.Test

class PluginCompatibilityTest {
	private fun manifest(
		id: String = "test.plugin",
		min: String = "1.0.0",
		max: String? = null,
		dependencies: List<String> = emptyList(),
	) =
		PluginManifest(
			id = id,
			name = "Test",
			version = "1.0.0",
			description = "",
			author = "",
			mainClass = "com.example.TestPlugin",
			minIdeVersion = min,
			maxIdeVersion = max,
			dependencies = dependencies,
		)

	@Test
	fun `version comparison is numeric per segment and ignores build metadata`() {
		assertThat(PluginCompatibility.compareVersions("1.0.0+gh.r05-local", "1.0.0")).isEqualTo(0)
		assertThat(PluginCompatibility.compareVersions("1.2", "1.2.0")).isEqualTo(0)
		assertThat(PluginCompatibility.compareVersions("26.5", "26.42")).isLessThan(0)
		assertThat(PluginCompatibility.compareVersions("26.42", "26.42")).isEqualTo(0)
		assertThat(PluginCompatibility.compareVersions("2.0.0", "1.9.9")).isGreaterThan(0)
		assertThat(PluginCompatibility.compareVersions("v1.3.0", "1.3.0")).isEqualTo(0)
		assertThat(PluginCompatibility.compareVersions("1.0.0-rc1", "1.0.0")).isEqualTo(0)
	}

	@Test
	fun `host below min_ide_version is incompatible and names both versions`() {
		val result = PluginCompatibility.checkHost(manifest(min = "2.0.0"), "1.5.0")

		assertThat(result).isInstanceOf(PluginCompatibility.Result.Incompatible::class.java)
		val reason = (result as PluginCompatibility.Result.Incompatible).reason
		assertThat(reason).contains("2.0.0")
		assertThat(reason).contains("1.5.0")
	}

	@Test
	fun `host above max_ide_version is incompatible`() {
		val result = PluginCompatibility.checkHost(manifest(min = "1.0.0", max = "2.0.0"), "2.1.0")

		assertThat(result).isInstanceOf(PluginCompatibility.Result.Incompatible::class.java)
	}

	@Test
	fun `host inside the declared range is compatible`() {
		assertThat(
			PluginCompatibility.checkHost(
				manifest(min = "1.0.0", max = "2.0.0"),
				"1.4.0+gh.r06-local",
			),
		).isEqualTo(PluginCompatibility.Result.Compatible)
	}

	@Test
	fun `blank min version and absent max version impose no limit`() {
		assertThat(PluginCompatibility.checkHost(manifest(min = "", max = null), "0.1.0"))
			.isEqualTo(PluginCompatibility.Result.Compatible)
	}

	@Test
	fun `missing dependencies list ignores enabled ids blank entries and self references`() {
		val manifest =
			manifest(
				id = "me",
				dependencies = listOf("base", "me", " ", "extra"),
			)

		assertThat(PluginCompatibility.missingDependencies(manifest, setOf("base")))
			.containsExactly("extra")
		assertThat(PluginCompatibility.missingDependencies(manifest, setOf("base", "extra")))
			.isEmpty()
	}
}
