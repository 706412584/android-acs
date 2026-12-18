package org.appdevforall.codeonthego.plugins.manager.services

import org.appdevforall.codeonthego.plugins.services.IdeFeatureFlagService
import com.tom.rv2ide.utils.Experiments

class IdeFeatureFlagServiceImpl : IdeFeatureFlagService {
	override fun isExperimentsEnabled(): Boolean = Experiments.enabled
}
