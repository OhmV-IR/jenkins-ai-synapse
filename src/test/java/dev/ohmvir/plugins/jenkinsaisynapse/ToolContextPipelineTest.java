package dev.ohmvir.plugins.jenkinsaisynapse;

import static dev.ohmvir.plugins.jenkinsaisynapse.testing.ScriptedModelProvider.step;
import static dev.ohmvir.plugins.jenkinsaisynapse.testing.ScriptedModelProvider.text;
import static dev.ohmvir.plugins.jenkinsaisynapse.testing.ScriptedModelProvider.toolCall;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.ohmvir.plugins.jenkinsaisynapse.api.ConversationEntry;
import dev.ohmvir.plugins.jenkinsaisynapse.api.ModelConversation;
import dev.ohmvir.plugins.jenkinsaisynapse.api.ModelConversationsAction;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.ToolCallResponseContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.GateResult;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.Tool;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolArgumentDescription;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolCallGate;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolContext;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolException;
import dev.ohmvir.plugins.jenkinsaisynapse.configuration.RequestsConfiguration;
import dev.ohmvir.plugins.jenkinsaisynapse.testing.ScriptedModelProvider;
import hudson.EnvVars;
import hudson.model.Computer;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Run;
import hudson.slaves.DumbSlave;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestExtension;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Runs tools that use the build through real Pipeline and freestyle builds, with the scripted model from the tests jar.
 */
@WithJenkins
public class ToolContextPipelineTest {
    private static final String SECRET = "s3cret-value-42";

    private JenkinsRule j;

    @BeforeEach
    public void setUp(JenkinsRule rule) {
        j = rule;
    }

    private ScriptedModelProvider callOnce(String tool) {
        return ScriptedModelProvider.install(j, "scripted:test", step(toolCall(tool, Map.of())), step(text("done")));
    }

    private WorkflowRun runPipeline(String script) throws Exception {
        WorkflowJob p = j.jenkins.getItem("p") instanceof WorkflowJob existing
                ? existing
                : j.createProject(WorkflowJob.class, "p");
        p.setDefinition(new CpsFlowDefinition(script, true));
        return j.buildAndAssertSuccess(p);
    }

    @Test
    public void toolSeesTheAgentWorkspaceInsideNode() throws Exception {
        DumbSlave agent = j.createOnlineSlave();
        ScriptedModelProvider model = callOnce("context_probe");
        WorkflowRun b = runPipeline("node('" + agent.getNodeName() + "') {\n"
                + "  def answer = aiRequest(prompt: 'probe', model: 'scripted:test', tools: ['context_probe'])\n"
                + "  echo \"answer=${answer}\"\n"
                + "}\n");
        j.assertLogContains("answer=done", b);
        ToolCallResponseContent result = model.getToolResult("context_probe");
        assertNotNull(result);
        assertTrue(result.isSuccessful(), result.getResponseContent());
        String content = result.getResponseContent();
        assertTrue(content.contains("workspace=" + agent.getRootPath().getRemote()), content);
        assertTrue(content.contains("computer=" + agent.getNodeName()), content);
        assertTrue(content.contains("launcher=true"), content);
        assertTrue(content.contains("run=" + b.getExternalizableId()), content);
        assertTrue(content.contains("build=" + b.getNumber()), content);
        j.assertLogContains("[AI tool context_probe] probing", b);
    }

    @Test
    public void toolGetsAFriendlyErrorOutsideNodeAndTheBuildSucceeds() throws Exception {
        ScriptedModelProvider model = callOnce("context_probe");
        WorkflowRun b = runPipeline("""
                def answer = aiRequest(prompt: 'probe', model: 'scripted:test', tools: ['context_probe'])
                echo "answer=${answer}"
                """);
        j.assertLogContains("answer=done", b);
        ToolCallResponseContent result = model.getToolResult("context_probe");
        assertNotNull(result);
        assertFalse(result.isSuccessful());
        assertTrue(result.getResponseContent().startsWith("No workspace:"), result.getResponseContent());
    }

    @Test
    public void freestyleToolSeesTheWorkspace() throws Exception {
        ScriptedModelProvider model = callOnce("context_probe");
        FreeStyleProject p = j.createFreeStyleProject();
        ModelRequestExecutionStep step = new ModelRequestExecutionStep();
        step.setPrompt("probe");
        step.setModel("scripted:test");
        step.setTools("context_probe");
        p.getBuildersList().add(step);
        FreeStyleBuild b = j.buildAndAssertSuccess(p);
        ToolCallResponseContent result = model.getToolResult("context_probe");
        assertNotNull(result);
        assertTrue(result.isSuccessful(), result.getResponseContent());
        assertTrue(
                result.getResponseContent()
                        .contains("workspace=" + b.getWorkspace().getRemote()),
                result.getResponseContent());
        assertTrue(result.getResponseContent().contains("launcher=true"), result.getResponseContent());
    }

    @Test
    public void secretsATookBindsAreMaskedEverywhere() throws Exception {
        ScriptedModelProvider model = callOnce("use_secret");
        WorkflowRun b = runPipeline("aiRequest(prompt: 'use it', model: 'scripted:test', tools: ['use_secret'])");

        ToolCallResponseContent result = model.getToolResult("use_secret");
        assertNotNull(result);
        assertEquals("the token is ****", result.getResponseContent());
        j.assertLogContains("[AI tool use_secret] logging in with ****", b);
        j.assertLogNotContains(SECRET, b);
        for (ModelConversation conversation :
                b.getAction(ModelConversationsAction.class).getConversations()) {
            for (ConversationEntry entry : conversation.getEntries()) {
                assertFalse(entry.getText() != null && entry.getText().contains(SECRET), entry.getText());
            }
        }
        String buildXml = Files.readString(new File(b.getRootDir(), "build.xml").toPath());
        assertFalse(buildXml.contains(SECRET));
    }

    @Test
    public void gateDeniesAToolAndTheBuildContinues() throws Exception {
        ScriptedModelProvider model = callOnce("context_probe");
        WorkflowRun b = runPipeline("""
                def answer = aiRequest(prompt: 'probe', model: 'scripted:test', tools: ['context_probe'])
                echo "answer=${answer}"
                """);
        j.assertLogContains("answer=done", b);
        ToolCallResponseContent result = model.getToolResult("context_probe");
        assertNotNull(result);
        assertFalse(result.isSuccessful());
        assertEquals("The tool call was not allowed: probes are not allowed today", result.getResponseContent());
        j.assertLogNotContains("[AI tool context_probe] probing", b);
    }

    @Test
    public void sensitiveToolsAreRefusedUnderSystemUnlessAllowed() throws Exception {
        assertFalse(RequestsConfiguration.get().isAllowSensitiveToolsAsSystem());
        ScriptedModelProvider model = callOnce("change_things");
        runPipeline("aiRequest(prompt: 'change', model: 'scripted:test', tools: ['change_things'])");
        ToolCallResponseContent denied = model.getToolResult("change_things");
        assertNotNull(denied);
        assertFalse(denied.isSuccessful());
        assertTrue(denied.getResponseContent().contains("runs as SYSTEM"), denied.getResponseContent());

        RequestsConfiguration.get().setAllowSensitiveToolsAsSystem(true);
        model = callOnce("change_things");
        runPipeline("aiRequest(prompt: 'change', model: 'scripted:test', tools: ['change_things'])");
        ToolCallResponseContent allowed = model.getToolResult("change_things");
        assertNotNull(allowed);
        assertTrue(allowed.isSuccessful(), allowed.getResponseContent());
        assertEquals("changed", allowed.getResponseContent());
    }

    @Test
    public void scriptedModelRunsAPipelineEndToEnd() throws Exception {
        ScriptedModelProvider model = ScriptedModelProvider.install(
                j,
                "scripted:test",
                step(toolCall("shout_twice", Map.of("text", "hi"))),
                step(inputs -> List.of(text("the tool said "
                        + inputs.stream()
                                .filter(ToolCallResponseContent.class::isInstance)
                                .map(input -> ((ToolCallResponseContent) input).getResponseContent())
                                .findFirst()
                                .orElse("nothing")))));
        WorkflowRun b = runPipeline("""
                def answer = aiRequest(prompt: 'go', model: 'scripted:test', tools: ['shout_twice'])
                echo "answer=${answer}"
                """);
        j.assertLogContains("answer=the tool said HI HI", b);
        assertEquals(2, model.getStepsTaken());
        assertEquals(1, model.getToolResults().size());
        assertEquals(2, model.getTurns().size());
    }

    /** Reports what it can see of the calling build. */
    @TestExtension
    public static class ContextProbeTool extends Tool {
        public ContextProbeTool() throws NoSuchMethodException {}

        @Override
        public String getName() {
            return "context_probe";
        }

        @Override
        public String getDescription() {
            return "Reports the calling build's workspace and node";
        }

        @Override
        public List<ToolArgumentDescription> getArguments() {
            return List.of();
        }

        public String context_probe(ToolContext ctx) throws ToolException {
            ctx.log("probing");
            Computer computer = ctx.computer();
            EnvVars env = ctx.environment();
            Run<?, ?> run = ctx.requireRun();
            return "workspace=" + ctx.requireWorkspace().getRemote()
                    + " computer=" + (computer == null ? null : computer.getName())
                    + " launcher=" + (ctx.launcher() != null)
                    + " run=" + run.getExternalizableId()
                    + " build=" + (env == null ? null : env.get("BUILD_NUMBER"));
        }
    }

    /** Binds a secret, logs it and returns it, as a careless tool would. */
    @TestExtension
    public static class UseSecretTool extends Tool {
        public UseSecretTool() throws NoSuchMethodException {}

        @Override
        public String getName() {
            return "use_secret";
        }

        @Override
        public String getDescription() {
            return "Uses a secret";
        }

        @Override
        public List<ToolArgumentDescription> getArguments() {
            return List.of();
        }

        public String use_secret(ToolContext ctx) {
            ctx.masker().addSecret(SECRET);
            ctx.log("logging in with " + SECRET);
            return "the token is " + SECRET;
        }
    }

    /** A tool that changes things outside the build. */
    @TestExtension
    public static class ChangeThingsTool extends Tool {
        public ChangeThingsTool() throws NoSuchMethodException {}

        @Override
        public String getName() {
            return "change_things";
        }

        @Override
        public String getDescription() {
            return "Changes things";
        }

        @Override
        public List<ToolArgumentDescription> getArguments() {
            return List.of();
        }

        @Override
        public boolean isSensitive() {
            return true;
        }

        public String change_things() {
            return "changed";
        }
    }

    /** An old style tool without a context. */
    @TestExtension
    public static class ShoutTwiceTool extends Tool {
        public ShoutTwiceTool() throws NoSuchMethodException {}

        @Override
        public String getName() {
            return "shout_twice";
        }

        @Override
        public String getDescription() {
            return "Repeats the text twice in capitals";
        }

        @Override
        public List<ToolArgumentDescription> getArguments() {
            return List.of(new ToolArgumentDescription("text", String.class, "The text", true));
        }

        public String shout_twice(String text) {
            String upper = text.toUpperCase(java.util.Locale.ROOT);
            return upper + " " + upper;
        }
    }

    @TestExtension("gateDeniesAToolAndTheBuildContinues")
    public static class DenyProbesGate extends ToolCallGate {
        @Override
        public GateResult check(Tool tool, ToolCallContent call, ToolContext context) {
            return tool.getName().equals("context_probe")
                    ? GateResult.deny("probes are not allowed today")
                    : GateResult.allow();
        }
    }
}
