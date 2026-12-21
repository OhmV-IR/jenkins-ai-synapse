package dev.ohmvir.plugins.jenkinsaisynapse.testing;

import dev.ohmvir.plugins.jenkinsaisynapse.api.input.ModelInput;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ModelOutput;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.OutputTextContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jvnet.hudson.test.JenkinsRule;

/**
 * Short names for {@link ScriptedModelProvider}, so that tests read like the design notes:
 * <pre>{@code
 * import static dev.ohmvir.plugins.jenkinsaisynapse.testing.ScriptedModel.*;
 *
 * ScriptedModelProvider model = ScriptedModel.install(j, "scripted:test",
 *         step(toolCall("run_command", Map.of("command", "echo hi"))),
 *         step(text("done")));
 * }</pre>
 */
public final class ScriptedModel {
    private ScriptedModel() {}

    public static ScriptedModelProvider install(JenkinsRule j, String modelId, ScriptedModelProvider.Step... steps) {
        return ScriptedModelProvider.install(j, modelId, steps);
    }

    public static ScriptedModelProvider.Step step(ModelOutput... outputs) {
        return ScriptedModelProvider.step(outputs);
    }

    public static ScriptedModelProvider.Step step(Function<List<ModelInput>, List<ModelOutput>> respond) {
        return ScriptedModelProvider.step(respond);
    }

    public static ToolCallContent toolCall(String name, Map<String, ?> arguments) {
        return ScriptedModelProvider.toolCall(name, arguments);
    }

    public static OutputTextContent text(String text) {
        return ScriptedModelProvider.text(text);
    }
}
