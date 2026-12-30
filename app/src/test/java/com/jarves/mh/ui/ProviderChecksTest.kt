package com.jarves.mh.ui

import com.jarves.mh.model.AgentKind
import com.jarves.mh.model.ProviderKind
import com.jarves.mh.model.ProviderProfile
import com.jarves.mh.network.DiscoveredModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderChecksTest {
    private val profile = ProviderProfile(ProviderKind.XINDU, hasSecret = true)
    private val state = AppUiState(agentKind = AgentKind.DEEPSEEK_HARNESS, provider = profile)

    @Test
    fun manualResultSupersedesPreviousStatusWithoutAnotherPing() {
        assertEquals(ApiPingStatus.OK, providerStatusForSelection(state, profile, false, true))
        val online = state.copy(apiPingStatus = ApiPingStatus.OK)
        assertEquals(ApiPingStatus.FAILED, providerStatusForSelection(online, profile, false, false))
        assertEquals(ApiPingStatus.PINGING, providerStatusForSelection(online, profile, true, true))
    }

    @Test
    fun savingASubscriptionTokenDoesNotOverrideTheConnectionTest() {
        val subscription = ProviderProfile(ProviderKind.CLAUDE, hasSecret = true)
        val saved = state.copy(agentKind = AgentKind.CLAUDE_CODE, provider = subscription)
        assertEquals(ApiPingStatus.IDLE, providerStatusForSelection(saved, subscription, testing = true, checked = null))
        for (ping in ApiPingStatus.entries) {
            assertEquals(ping, providerStatusForSelection(saved.copy(apiPingStatus = ping), subscription, false, true))
        }
    }

    @Test
    fun aDraftDoesNotDisplayAnotherConnectionsStatus() {
        val failed = state.copy(apiPingStatus = ApiPingStatus.FAILED)
        assertEquals(ApiPingStatus.FAILED, providerStatusForSelection(failed, profile.copy(hasSecret = false), false, null))
        for (draft in listOf(profile.copy(model = "gemini-4-argon"), ProviderProfile(ProviderKind.DEEPSEEK))) {
            assertEquals(ApiPingStatus.IDLE, providerStatusForSelection(failed, draft, false, null))
        }
    }

    @Test
    fun catalogBelongsToTheActiveVaultEntry() {
        val models = listOf(DiscoveredModel("account-a-model"))
        val catalog = ProviderCatalog("a", models)
        assertEquals(models, catalog.modelsFor("a"))
        assertTrue(catalog.modelsFor("b").isEmpty())
        assertTrue(catalog.modelsFor(null).isEmpty())
    }
}
