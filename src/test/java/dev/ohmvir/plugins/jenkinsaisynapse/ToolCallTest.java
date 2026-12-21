package dev.ohmvir.plugins.jenkinsaisynapse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.ToolCallResponseContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.Tool;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolArgumentDescription;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolContext;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

public class ToolCallTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static class RepeatTool extends Tool {
        public RepeatTool() throws NoSuchMethodException {}

        @Override
        public String getName() {
            return "repeat";
        }

        @Override
        public String getDescription() {
            return "Repeats text";
        }

        @Override
        public List<ToolArgumentDescription> getArguments() {
            return List.of(
                    new ToolArgumentDescription("text", String.class, "Text to repeat", true),
                    new ToolArgumentDescription("times", Integer.class, "How many times, defaults to 1", false));
        }

        public String repeat(String text, Integer times) {
            if (text.equals("boom")) {
                throw new IllegalStateException("exploded");
            }
            return text.repeat(times == null ? 1 : times);
        }
    }

    public static class NoOutputTool extends Tool {
        public NoOutputTool() throws NoSuchMethodException {}

        @Override
        public String getName() {
            return "noOutput";
        }

        @Override
        public String getDescription() {
            return "Does nothing";
        }

        @Override
        public List<ToolArgumentDescription> getArguments() {
            return List.of();
        }

        public void noOutput() {}
    }

    /** A tool that takes the context first, and remembers the last one it got. */
    public static class ContextTool extends Tool {
        ToolContext lastContext;

        public ContextTool() throws NoSuchMethodException {}

        @Override
        public String getName() {
            return "withContext";
        }

        @Override
        public String getDescription() {
            return "Reports what it knows about the build";
        }

        @Override
        public List<ToolArgumentDescription> getArguments() {
            return List.of(new ToolArgumentDescription("text", String.class, "Some text", true));
        }

        public String withContext(ToolContext context, String text) throws ToolException {
            lastContext = context;
            if (text.equals("workspace")) {
                return context.requireWorkspace().getRemote();
            }
            if (text.equals("refuse")) {
                throw new ToolException("I will not do that, try asking politely.");
            }
            return context.conversationId() + ":" + text;
        }
    }

    private static ToolCallContent call(String json) throws Exception {
        return new ToolCallContent("call-1", json == null ? null : (ObjectNode) MAPPER.readTree(json), "repeat");
    }

    @Test
    public void validCallSucceeds() throws Exception {
        ToolCallResponseContent response = new RepeatTool().callTool(call("{\"text\": \"ab\", \"times\": 2}"));
        assertTrue(response.isSuccessful());
        assertEquals("abab", response.getResponseContent());
        assertEquals("call-1", response.getToolUseId());
        assertInstanceOf(RepeatTool.class, response.getCalledTool());
    }

    @Test
    public void optionalArgumentMayBeOmitted() throws Exception {
        ToolCallResponseContent response = new RepeatTool().callTool(call("{\"text\": \"ab\"}"));
        assertTrue(response.isSuccessful());
        assertEquals("ab", response.getResponseContent());
    }

    @Test
    public void missingRequiredArgumentIsAnError() throws Exception {
        ToolCallResponseContent response = new RepeatTool().callTool(call("{\"times\": 2}"));
        assertFalse(response.isSuccessful());
        assertEquals("call-1", response.getToolUseId());
        assertTrue(response.getResponseContent().contains("text"), response.getResponseContent());
    }

    @Test
    public void missingArgumentsObjectIsAnError() throws Exception {
        assertFalse(new RepeatTool().callTool(call(null)).isSuccessful());
    }

    @Test
    public void wronglyTypedArgumentIsAnError() throws Exception {
        assertFalse(new RepeatTool().callTool(call("{\"text\": 5}")).isSuccessful());
        assertFalse(new RepeatTool()
                .callTool(call("{\"text\": \"a\", \"times\": \"2\"}"))
                .isSuccessful());
        assertFalse(new RepeatTool()
                .callTool(call("{\"text\": \"a\", \"times\": 2.5}"))
                .isSuccessful());
    }

    @Test
    public void unknownArgumentIsAnError() throws Exception {
        assertFalse(new RepeatTool()
                .callTool(call("{\"text\": \"a\", \"other\": 1}"))
                .isSuccessful());
    }

    @Test
    public void exceptionInToolIsAnError() throws Exception {
        ToolCallResponseContent response = new RepeatTool().callTool(call("{\"text\": \"boom\"}"));
        assertFalse(response.isSuccessful());
        assertTrue(response.getResponseContent().contains("exploded"), response.getResponseContent());
    }

    @Test
    public void voidToolSucceedsWithEmptyContent() throws Exception {
        ToolCallResponseContent response = new NoOutputTool().callTool(call("{}"));
        assertTrue(response.isSuccessful());
        assertEquals("", response.getResponseContent());
    }

    @Test
    public void toolWithALeadingContextGetsTheContext() throws Exception {
        ContextTool tool = new ContextTool();
        assertTrue(tool.takesContext());
        assertFalse(new RepeatTool().takesContext());
        UUID id = UUID.randomUUID();
        ToolContext context = ToolContext.builder().conversationId(id).build();
        ToolCallResponseContent response = tool.callTool(call("{\"text\": \"hi\"}"), context);
        assertTrue(response.isSuccessful(), response.getResponseContent());
        assertEquals(id + ":hi", response.getResponseContent());
        assertNotNull(tool.lastContext);
        assertEquals("withContext", tool.lastContext.toolName());
        assertSame(context.attributes(), tool.lastContext.attributes());
    }

    @Test
    public void toolWithAContextGetsAnEmptyOneFromTheOldEntryPoint() throws Exception {
        ContextTool tool = new ContextTool();
        ToolCallResponseContent response = tool.callTool(call("{\"text\": \"hi\"}"));
        assertTrue(response.isSuccessful(), response.getResponseContent());
        assertNotNull(tool.lastContext);
        assertNull(tool.lastContext.run());
        assertNull(tool.lastContext.workspace());
        assertNull(tool.lastContext.launcher());
    }

    @Test
    public void missingWorkspaceIsAFriendlyError() throws Exception {
        ToolCallResponseContent response =
                new ContextTool().callTool(call("{\"text\": \"workspace\"}"), ToolContext.none());
        assertFalse(response.isSuccessful());
        assertTrue(response.getResponseContent().startsWith("No workspace:"), response.getResponseContent());
        assertTrue(response.getResponseContent().contains("node"), response.getResponseContent());
    }

    @Test
    public void toolExceptionReturnsExactlyItsMessage() throws Exception {
        ToolCallResponseContent response =
                new ContextTool().callTool(call("{\"text\": \"refuse\"}"), ToolContext.none());
        assertFalse(response.isSuccessful());
        assertEquals("I will not do that, try asking politely.", response.getResponseContent());
        assertEquals("call-1", response.getToolUseId());
    }

    @Test
    public void argumentChecksStillApplyToToolsWithAContext() throws Exception {
        assertFalse(new ContextTool().callTool(call("{}"), ToolContext.none()).isSuccessful());
        assertFalse(new ContextTool()
                .callTool(call("{\"text\": 3}"), ToolContext.none())
                .isSuccessful());
    }

    @Test
    public void toolsAreNotSensitiveByDefault() throws Exception {
        assertFalse(new RepeatTool().isSensitive());
    }
}
