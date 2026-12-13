package dev.ohmvir.plugins.jenkinsaisynapse.testing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.ohmvir.plugins.jenkinsaisynapse.api.client.ModelClient;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.ModelInput;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.ToolCallResponseContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelCapability;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelData;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelInputType;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelOutputType;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelProvider;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelRegistry;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.RegisteredModel;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ModelOutput;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.OutputTextContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.TokenUtilizationContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent;
import dev.ohmvir.plugins.jenkinsaisynapse.configuration.models.ModelConfiguration;
import hudson.model.Descriptor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.jvnet.hudson.test.JenkinsRule;

/**
 * A fake model for tests of tool plugins: it answers with a scripted list of steps, such as tool calls followed by a
 * final text, and records the tool results it receives, so that a test can run a real Pipeline or freestyle build
 * through the real request path (permissions, gates, masking) without a real model.
 *
 * <pre>{@code
 * ScriptedModelProvider model = ScriptedModelProvider.install(j, "scripted:test",
 *         step(toolCall("run_command", Map.of("command", "echo hi"))),
 *         step(text("done")));
 * j.buildAndAssertSuccess(job);   // the job runs aiRequest(prompt: 'x', model: 'scripted:test', tools: [...])
 * assertTrue(model.getToolResult("run_command").getResponseContent().contains("hi"));
 * }</pre>
 *
 * Each call to the model takes the next step, across all requests, until the script runs out; after that the model
 * answers with {@link #SCRIPT_ENDED}. The model is installed directly in the {@link ModelRegistry}, not in the saved
 * configuration, and replaces the models registered there.
 *
 * <p>Published in core's {@code tests} jar: depend on {@code dev.ohmvir.plugins:jenkinsaisynapse} with
 * {@code <classifier>tests</classifier>} (or {@code <type>test-jar</type>}) and {@code <scope>test</scope>}.
 */
public class ScriptedModelProvider extends ModelProvider<ScriptedModelProvider.ScriptedModelConfiguration> {
    /** The text the model answers with once the script has run out. */
    public static final String SCRIPT_ENDED = "(the scripted model has no more steps)";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicInteger CALL_IDS = new AtomicInteger();

    private final List<Step> steps;
    private int nextStep;
    private final List<List<ModelInput>> turns = new ArrayList<>();
    private final List<ToolCallResponseContent> toolResults = new ArrayList<>();
    /** The tool results already recorded, by identity: each turn repeats the earlier ones. */
    private final Set<ToolCallResponseContent> seenResults = Collections.newSetFromMap(new IdentityHashMap<>());

    public ScriptedModelProvider(List<Step> steps) {
        super(ScriptedModelConfiguration.class);
        this.steps = List.copyOf(steps);
    }

    /**
     * Registers a scripted model with this id, replacing the registered models, for the Jenkins the rule runs.
     *
     * @param j The running Jenkins
     * @param modelId The id, such as {@code scripted:test}, which requests can name with {@code model}
     * @param steps What the model answers, one step per call
     * @return The provider, to read what the model received
     */
    public static ScriptedModelProvider install(JenkinsRule j, String modelId, Step... steps) {
        Objects.requireNonNull(j, "j");
        return install(modelId, steps);
    }

    /** Same as {@link #install(JenkinsRule, String, Step...)}, for a Jenkins that is already running. */
    public static ScriptedModelProvider install(String modelId, Step... steps) {
        int colon = modelId.indexOf(':');
        if (colon <= 0 || colon == modelId.length() - 1) {
            throw new IllegalArgumentException("A model id is <provider>:<model>, such as scripted:test");
        }
        ScriptedModelProvider provider = new ScriptedModelProvider(Arrays.asList(steps));
        ScriptedModelConfiguration configuration;
        try {
            configuration =
                    new ScriptedModelConfiguration(modelId.substring(0, colon), modelId.substring(colon + 1));
        } catch (Descriptor.FormException e) {
            throw new IllegalArgumentException(e);
        }
        ModelRegistry.get()
                .setModels(List.of(new RegisteredModel(configuration, provider, provider.describe(configuration))));
        return provider;
    }

    /** @return A step that answers with these outputs. */
    public static Step step(ModelOutput... outputs) {
        List<ModelOutput> fixed = List.of(outputs);
        return inputs -> fixed;
    }

    /** @return A step that computes its answer from all the inputs of the turn, such as earlier tool results. */
    public static Step step(Function<List<ModelInput>, List<ModelOutput>> respond) {
        return respond::apply;
    }

    /** @return A call of a tool with these arguments, with a unique call id. */
    public static ToolCallContent toolCall(String name, Map<String, ?> arguments) {
        ObjectNode node = MAPPER.valueToTree(arguments);
        return new ToolCallContent("scripted-call-" + CALL_IDS.incrementAndGet(), node, name);
    }

    /** @return A text answer. */
    public static OutputTextContent text(String text) {
        return new OutputTextContent(text);
    }

    /** @return The tool results the model received, in order. */
    public synchronized List<ToolCallResponseContent> getToolResults() {
        return List.copyOf(toolResults);
    }

    /** @return The last result of the named tool the model received, or null if it received none. */
    public synchronized @Nullable ToolCallResponseContent getToolResult(String toolName) {
        for (int i = toolResults.size() - 1; i >= 0; i--) {
            ToolCallResponseContent result = toolResults.get(i);
            if (result.getCalledTool() != null
                    && toolName.equals(result.getCalledTool().getName())) {
                return result;
            }
        }
        return null;
    }

    /** @return The inputs of every call to the model, in order. */
    public synchronized List<List<ModelInput>> getTurns() {
        return List.copyOf(turns);
    }

    /** @return How many steps of the script were used. */
    public synchronized int getStepsTaken() {
        return nextStep;
    }

    private synchronized List<ModelOutput> takeStep(List<ModelInput> turnInputs) {
        turns.add(List.copyOf(turnInputs));
        for (ModelInput input : turnInputs) {
            if (input instanceof ToolCallResponseContent result && seenResults.add(result)) {
                toolResults.add(result);
            }
        }
        if (nextStep >= steps.size()) {
            return List.of(new OutputTextContent(SCRIPT_ENDED));
        }
        List<ModelOutput> outputs = steps.get(nextStep++).respond(List.copyOf(turnInputs));
        List<ModelOutput> withUsage = new ArrayList<>(outputs);
        withUsage.add(new TokenUtilizationContent(1, 1, 0));
        return withUsage;
    }

    @Override
    protected ModelData describe(ScriptedModelConfiguration configuration) {
        ModelData data = new ModelData(configuration);
        data.setInputs(new ArrayList<>(List.of(
                ModelInputType.TEXT,
                ModelInputType.IMAGE,
                ModelInputType.AUDIO,
                ModelInputType.VIDEO,
                ModelInputType.FILE)));
        data.setOutputs(new ArrayList<>(List.of(ModelOutputType.UNSTRUCTURED_TEXT)));
        data.setCapabilities(new ArrayList<>(List.of(
                ModelCapability.TOOLS,
                ModelCapability.TOKEN_USAGE_METRICS,
                ModelCapability.ADJUSTABLE_SYSTEM_PROMPT,
                ModelCapability.CUSTOM_TEMPERATURE,
                ModelCapability.OUTPUT_TOKEN_LIMITING,
                ModelCapability.CUSTOM_TOP_P,
                ModelCapability.CUSTOM_TOP_K,
                ModelCapability.CUSTOM_STOP_SEQUENCES)));
        data.setMaxTemperature(2.0);
        return data;
    }

    @Override
    protected ModelClient createClient(ScriptedModelConfiguration configuration) {
        return (modelData, request, turnInputs) -> takeStep(turnInputs);
    }

    /** One answer of the scripted model. */
    @FunctionalInterface
    public interface Step {
        /**
         * @param turnInputs Everything sent to the model in this call, including earlier tool results
         * @return The model's outputs for the call
         */
        List<ModelOutput> respond(List<ModelInput> turnInputs);
    }

    /** The configuration of a scripted model; only ever registered directly, never saved. */
    public static final class ScriptedModelConfiguration extends ModelConfiguration {
        private final String providerType;

        ScriptedModelConfiguration(String providerType, String modelName) throws Descriptor.FormException {
            super(modelName, modelName);
            this.providerType = providerType;
        }

        @Override
        public String getProviderType() {
            return providerType;
        }
    }
}
