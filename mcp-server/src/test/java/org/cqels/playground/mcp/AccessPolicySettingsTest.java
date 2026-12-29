package org.cqels.playground.mcp;

import org.cqels.mcp.server.CqelsMcpServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccessPolicySettingsTest {

    private static final String POLICY = "CQELS_MCP_ACCESS_POLICY";
    private static final String TOOL = "CQELS_MCP_ACCESS_POLICY_TOOL";

    @Test
    void nothingSetLeavesTheServerWithoutAPolicy() {
        CqelsMcpServerConfig config = configure(Map.of(), Map.of());
        assertTrue(config.getAccessPolicies().isEmpty());
        assertFalse(config.isAccessPolicyTool());
    }

    @Test
    void theEnvironmentGrantsLabelsByRole() {
        CqelsMcpServerConfig config = configure(
                Map.of(POLICY, " dispatcher = ops , * ; driver=* ", TOOL, "TRUE"), Map.of());
        assertEquals(Map.of("dispatcher", List.of("ops", "*"), "driver", List.of("*")), config.getAccessPolicies());
        assertTrue(config.isAccessPolicyTool());
    }

    @Test
    void aSystemPropertyWinsAndABlankOneTurnsTheSettingOff() {
        Map<String, String> env = Map.of(POLICY, "driver=*", TOOL, "true");
        CqelsMcpServerConfig other = configure(env,
                Map.of("cqels.mcp.accessPolicy", "ops=ops", "cqels.mcp.accessPolicyTool", "false"));
        assertEquals(Map.of("ops", List.of("ops")), other.getAccessPolicies());
        assertFalse(other.isAccessPolicyTool());
        assertTrue(configure(env, Map.of("cqels.mcp.accessPolicy", " ")).getAccessPolicies().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"driver", "driver=", "=ops", "driver=ops,,x", "driver=*;", "driver=*;driver=ops"})
    void aMalformedPolicyRefusesTheStart(String policy) {
        assertThrows(IllegalArgumentException.class, () -> configure(Map.of(POLICY, policy), Map.of()));
    }

    @Test
    void aMalformedToolSwitchRefusesTheStart() {
        assertThrows(IllegalArgumentException.class, () -> configure(Map.of(TOOL, "yes"), Map.of()));
    }

    private static CqelsMcpServerConfig configure(Map<String, String> env, Map<String, String> prop) {
        CqelsMcpServerConfig.Builder builder = CqelsMcpServerConfig.builder();
        AccessPolicySettings.apply(builder, env::get, prop::get);
        return builder.build();
    }
}
