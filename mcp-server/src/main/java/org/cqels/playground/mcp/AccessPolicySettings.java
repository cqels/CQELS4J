package org.cqels.playground.mcp;

import org.cqels.mcp.server.CqelsMcpServerConfig;

import java.util.Arrays;
import java.util.function.UnaryOperator;

/**
 * The access-policy settings of the published {@code cqels-mcp} jar, read the same way here: that
 * jar's own launcher parses them, and its parser is not public, so embedding the server without
 * this ignored them. A server that silently runs without the policy it was given answers every
 * read, so a malformed value refuses the start.
 */
final class AccessPolicySettings {

    /** {@code role=label,label;role=label}; the label {@code *} also grants unlabelled statements. */
    static final String ENV_POLICY = "CQELS_MCP_ACCESS_POLICY";
    static final String PROP_POLICY = "cqels.mcp.accessPolicy";

    /** {@code true} offers {@code set_access_policy}, with which any client can grant itself any label. */
    static final String ENV_TOOL = "CQELS_MCP_ACCESS_POLICY_TOOL";
    static final String PROP_TOOL = "cqels.mcp.accessPolicyTool";

    /** Applies the settings to {@code config}; a system property wins over its
     *  environment variable, a blank one included, which leaves the setting off. */
    static void apply(CqelsMcpServerConfig.Builder config, UnaryOperator<String> env, UnaryOperator<String> prop) {
        String tool = setting(env, prop, ENV_TOOL, PROP_TOOL);
        if (tool != null) {
            if (!tool.equalsIgnoreCase("true") && !tool.equalsIgnoreCase("false")) {
                throw new IllegalArgumentException(ENV_TOOL + " / " + PROP_TOOL
                        + " must be 'true' or 'false', not: " + tool);
            }
            config.accessPolicyTool(tool.equalsIgnoreCase("true"));
        }
        String policy = setting(env, prop, ENV_POLICY, PROP_POLICY);
        if (policy != null) {
            for (String grant : policy.split(";", -1)) {
                int eq = grant.indexOf('=');
                if (eq < 0) {
                    throw new IllegalArgumentException(ENV_POLICY + " / " + PROP_POLICY
                            + " must be role=label,label;role=label, not: " + policy);
                }
                // the builder rejects a blank role, a blank label and a role given twice
                config.accessPolicy(grant.substring(0, eq).strip(),
                        Arrays.stream(grant.substring(eq + 1).split(",", -1)).map(String::strip).toList());
            }
        }
    }

    private static String setting(UnaryOperator<String> env, UnaryOperator<String> prop, String envName,
                                  String propName) {
        String value = prop.apply(propName);
        if (value == null) {
            value = env.apply(envName);
        }
        return value == null || value.isBlank() ? null : value.strip();
    }

    private AccessPolicySettings() { }
}
