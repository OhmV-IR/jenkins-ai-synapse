package dev.ohmvir.plugins.jenkinsaisynapse.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.GateResult;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.Tool;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolArgumentDescription;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolCallGate;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolContext;
import dev.ohmvir.plugins.jenkinsaisynapse.configuration.RequestsConfiguration;
import hudson.security.ACL;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestExtension;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;

/** The decisions of {@link ToolCallGate}s as the runner asks them, before each tool call. */
@WithJenkins
public class ToolCallGatesTest {
    public static class PlainTool extends Tool {
        public PlainTool() throws NoSuchMethodException {}

        @Override
        public String getName() {
            return "plain";
        }

        @Override
        public String getDescription() {
            return "Reads something";
        }

        @Override
        public List<ToolArgumentDescription> getArguments() {
            return List.of();
        }

        public String plain() {
            return "read";
        }
    }

    public static class SensitiveTool extends PlainTool {
        public SensitiveTool() throws NoSuchMethodException {}

        @Override
        public boolean isSensitive() {
            return true;
        }
    }

    private static ToolCallContent call(Tool tool) {
        return new ToolCallContent("call-1", JsonNodeFactory.instance.objectNode(), tool.getName());
    }

    private static ToolContext runningAs(Authentication authentication) {
        return ToolContext.builder().authentication(authentication).build();
    }

    @Test
    public void everyGateAllowsAPlainTool(JenkinsRule j) throws Exception {
        Tool tool = new PlainTool();
        assertNull(AiRequestRunner.checkGates(tool, call(tool), runningAs(ACL.SYSTEM2)));
    }

    @Test
    public void sensitiveToolsAreDeniedUnderSystemByDefault(JenkinsRule j) throws Exception {
        Tool tool = new SensitiveTool();
        assertFalse(RequestsConfiguration.get().isAllowSensitiveToolsAsSystem());
        String denial = AiRequestRunner.checkGates(tool, call(tool), runningAs(ACL.SYSTEM2));
        assertNotNull(denial);
        assertTrue(denial.contains("runs as SYSTEM"), denial);
    }

    @Test
    public void sensitiveToolsAreAllowedForALimitedUser(JenkinsRule j) throws Exception {
        Tool tool = new SensitiveTool();
        assertNull(AiRequestRunner.checkGates(
                tool, call(tool), runningAs(new TestingAuthenticationToken("alice", "password", "authenticated"))));
    }

    @Test
    public void sensitiveToolsAreAllowedUnderSystemOnceAnAdministratorAllowsIt(JenkinsRule j) throws Exception {
        RequestsConfiguration.get().setAllowSensitiveToolsAsSystem(true);
        Tool tool = new SensitiveTool();
        assertNull(AiRequestRunner.checkGates(tool, call(tool), runningAs(ACL.SYSTEM2)));
        assertTrue(new RequestsConfiguration().isAllowSensitiveToolsAsSystem(), "the setting is saved");
    }

    @Test
    public void aDenyingGateGivesItsReason(JenkinsRule j) throws Exception {
        Tool tool = new PlainTool();
        assertEquals("not on Fridays", AiRequestRunner.checkGates(tool, call(tool), runningAs(ACL.SYSTEM2)));
    }

    @Test
    public void aFailingGateDeniesTheCall(JenkinsRule j) throws Exception {
        Tool tool = new PlainTool();
        String denial = AiRequestRunner.checkGates(tool, call(tool), runningAs(ACL.SYSTEM2));
        assertNotNull(denial);
        assertTrue(denial.contains("BrokenGate"), denial);
    }

    @TestExtension("aDenyingGateGivesItsReason")
    public static class FridayGate extends ToolCallGate {
        @Override
        public GateResult check(Tool tool, ToolCallContent call, ToolContext context) {
            return GateResult.deny("not on Fridays");
        }
    }

    @TestExtension("aFailingGateDeniesTheCall")
    public static class BrokenGate extends ToolCallGate {
        @Override
        public GateResult check(Tool tool, ToolCallContent call, ToolContext context) {
            throw new IllegalStateException("broken");
        }
    }
}
