package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent;
import dev.ohmvir.plugins.jenkinsaisynapse.configuration.RequestsConfiguration;
import hudson.Extension;
import hudson.security.ACL;

/**
 * The built-in gate: refuses {@linkplain Tool#isSensitive() sensitive} tools in builds that run as SYSTEM, unless an
 * administrator ticked "Allow sensitive tools in builds that run as SYSTEM" in the global configuration.
 */
@Extension(ordinal = 1000)
public class SystemSensitiveToolGate extends ToolCallGate {
    static final String DENIAL = "This tool changes things outside the build, and this build runs as SYSTEM, so"
            + " Jenkins does not let AI tools like it run here. Tell the user that an administrator needs to configure"
            + " the Authorize Project plugin so that builds run as a limited user, or allow sensitive tools in builds"
            + " that run as SYSTEM in the AI Requests settings.";

    @Override
    public GateResult check(Tool tool, ToolCallContent call, ToolContext context) {
        if (tool.isSensitive()
                && ACL.SYSTEM2.equals(context.authentication())
                && !RequestsConfiguration.get().isAllowSensitiveToolsAsSystem()) {
            return GateResult.deny(DENIAL);
        }
        return GateResult.allow();
    }
}
