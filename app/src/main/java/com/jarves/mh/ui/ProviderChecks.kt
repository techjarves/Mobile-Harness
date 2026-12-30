package com.jarves.mh.ui

import com.jarves.mh.model.AgentKind
import com.jarves.mh.model.ProviderKind
import com.jarves.mh.model.ProviderProfile
import com.jarves.mh.model.providerProtocolForAgent
import com.jarves.mh.network.DiscoveredModel

/** A catalog belongs to one vault entry. Never store the credential with it. */
internal class ProviderCatalog(private val keyId: String?, private val models: List<DiscoveredModel>) {
    fun modelsFor(activeId: String?): List<DiscoveredModel> = if (keyId == activeId) models else emptyList()
}

internal fun ProviderProfile.sameConnection(other: ProviderProfile, agent: AgentKind): Boolean =
    kind == other.kind && model == other.model && resolvedBaseUrl == other.resolvedBaseUrl &&
        providerProtocolForAgent(this, agent) == providerProtocolForAgent(other, agent) &&
        openRouterProviderOrder == other.openRouterProviderOrder &&
        openRouterAllowFallbacks == other.openRouterAllowFallbacks && customHeaders == other.customHeaders

internal fun providerStatusForSelection(
    state: AppUiState,
    profile: ProviderProfile,
    testing: Boolean,
    checked: Boolean?,
): ApiPingStatus {
    // The subscription row reports token storage. Only its separate ping tests connectivity.
    if (profile.kind != ProviderKind.CLAUDE) {
        if (testing) return ApiPingStatus.PINGING
        if (checked != null) return if (checked) ApiPingStatus.OK else ApiPingStatus.FAILED
    }
    return if (profile.sameConnection(state.provider, state.agentKind)) state.apiPingStatus else ApiPingStatus.IDLE
}
