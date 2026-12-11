package dev.ohmvir.plugins.jenkinsaisynapse.api.input;

import dev.ohmvir.plugins.jenkinsaisynapse.api.ModelContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.ModelConversation;
import dev.ohmvir.plugins.jenkinsaisynapse.api.client.ModelClient;
import dev.ohmvir.plugins.jenkinsaisynapse.api.client.ModelRequestException;
import dev.ohmvir.plugins.jenkinsaisynapse.api.client.ModelRequestListener;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelCapability;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelInputType;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelOutputType;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelRegistry;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.RegisteredModel;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionAnswer;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ModelOutput;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ModelOutputKind;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ModelResponse;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.skills.ReadSkillFileTool;
import dev.ohmvir.plugins.jenkinsaisynapse.api.skills.SkillData;
import dev.ohmvir.plugins.jenkinsaisynapse.api.tools.Tool;
import dev.ohmvir.plugins.jenkinsaisynapse.configuration.RequestsConfiguration;
import dev.ohmvir.plugins.jenkinsaisynapse.utils.DecisionUtils;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import jenkins.model.Jenkins;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

public class ModelRequest {
    private static final Logger LOGGER = Logger.getLogger(ModelRequest.class.getName());

    private final Set<ModelOutputKind<?>> requestedOutputs = new LinkedHashSet<>();
    private final Set<ModelCapability> explicitCapabilities = new LinkedHashSet<>();
    private final @Getter List<ModelInput> modelInputs = new ArrayList<>();
    private @Getter @Setter @Nullable String modelId;

    @Setter
    private @Nullable ModelConversation associatedConversation;
    /** Null until {@link #setMaxSteps(int)} is called, which means the global default applies. */
    private @Nullable Integer maxSteps;

    public ModelRequest() {}

    /**
     * Copies another request. The copy owns its own input, output and capability collections, so changing one request
     * never changes the other. The inputs themselves and the associated conversation are shared.
     */
    public ModelRequest(ModelRequest other) {
        Objects.requireNonNull(other, "other");
        requestedOutputs.addAll(other.requestedOutputs);
        explicitCapabilities.addAll(other.explicitCapabilities);
        modelInputs.addAll(other.modelInputs);
        modelId = other.modelId;
        associatedConversation = other.associatedConversation;
        maxSteps = other.maxSteps;
    }

    /**
     * The maximum number of times the model is called while this request runs. Each time the model calls tools, the
     * tool results are sent back to it in another step. Unless {@link #setMaxSteps(int)} was called, this is the
     * default from the global configuration (Manage Jenkins &gt; System), which is 25 out of the box. A copy of this
     * request looks the default up when it is asked, not when it is copied.
     */
    public int getMaxSteps() {
        return maxSteps != null ? maxSteps : getDefaultMaxSteps();
    }

    /**
     * The default maximum number of steps from the global configuration. This is
     * {@link RequestsConfiguration#DEFAULT_MAX_STEPS} when Jenkins is not running or the configuration is not
     * available, so requests can be used outside Jenkins.
     */
    public static int getDefaultMaxSteps() {
        if (Jenkins.getInstanceOrNull() == null) {
            return RequestsConfiguration.DEFAULT_MAX_STEPS;
        }
        try {
            return RequestsConfiguration.get().getMaxSteps();
        } catch (IllegalStateException e) {
            LOGGER.log(Level.FINE, "The AI requests configuration is not available, using the built-in default", e);
            return RequestsConfiguration.DEFAULT_MAX_STEPS;
        }
    }

    /** Sets the limit for this request, which takes precedence over the global default. */
    public void setMaxSteps(int maxSteps) {
        if (maxSteps <= 0) {
            throw new IllegalArgumentException("maxSteps must be greater than 0");
        }
        this.maxSteps = maxSteps;
    }

    public Set<ModelInputType> getInputTypes() {
        return modelInputs.stream()
                .map(ModelInput::getRequiredInputTypes)
                .flatMap(Set::stream)
                .collect(Collectors.toSet());
    }

    public Set<ModelOutputType> getOutputTypes() {
        return requestedOutputs.stream()
                .map(ModelOutputKind::requiredOutputTypes)
                .flatMap(Set::stream)
                .collect(Collectors.toSet());
    }

    public Set<ModelOutputKind<?>> getRequestedOutputs() {
        return Collections.unmodifiableSet(requestedOutputs);
    }

    public Set<ModelCapability> getRequiredCapabilities() {
        Set<ModelCapability> capabilities = modelInputs.stream()
                .map(ModelInput::getRequiredCapabilities)
                .flatMap(Set::stream)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        requestedOutputs.forEach(kind -> capabilities.addAll(kind.requiredCapabilities()));
        capabilities.addAll(explicitCapabilities);
        return capabilities;
    }

    public void requireCapability(ModelCapability capability) {
        explicitCapabilities.add(Objects.requireNonNull(capability, "capability"));
    }

    public void requestOutput(ModelOutputKind<?> outputKind) {
        requestedOutputs.add(Objects.requireNonNull(outputKind, "outputKind"));
    }

    public void removeOutputRequest(ModelOutputKind<?> outputKind) {
        requestedOutputs.remove(outputKind);
    }

    public void removeOutputTypeRequest(ModelOutputType outputType) {
        requestedOutputs.removeIf(kind -> kind.requiredOutputTypes().contains(outputType));
    }

    public void addInput(ModelInput input) {
        modelInputs.add(Objects.requireNonNull(input, "input"));
    }

    public void attachTool(Tool tool) {
        addInput(new InputToolContent(Objects.requireNonNull(tool, "tool")));
    }

    public void attachTool(String toolName) {
        Tool tool = dev.ohmvir.plugins.jenkinsaisynapse.api.tools.ToolRegistry.getTool(toolName);
        if (tool == null) {
            throw new IllegalArgumentException("No tool named '" + toolName + "' is registered");
        }
        attachTool(tool);
    }

    public void attachSkill(SkillData skill) {
        addInput(new InputSkillContent(Objects.requireNonNull(skill, "skill")));
    }

    public boolean hasInputType(Class<?> clazz) {
        return modelInputs.stream().anyMatch(clazz::isInstance);
    }

    public <T> @Nullable T getInput(Class<T> clazz) {
        return modelInputs.stream()
                .filter(clazz::isInstance)
                .map(clazz::cast)
                .findFirst()
                .orElse(null);
    }

    /**
     * @return The decision questions in this request, in the order they were added. A model with
     *     {@link ModelCapability#DECISIONS} answers each of them with a {@link DecisionAnswer} of the same name.
     */
    public List<DecisionQuestion> getDecisionQuestions() {
        return modelInputs.stream()
                .filter(DecisionQuestion.class::isInstance)
                .map(DecisionQuestion.class::cast)
                .toList();
    }

    /**
     * Converts attached skills to a system prompt and a skill-file tool that serves only those skills. This prepares a
     * fresh request before model selection. Calling it again once the skills are expanded has no effect.
     */
    public void expandSkills() {
        List<SkillData> skills = modelInputs.stream()
                .filter(InputSkillContent.class::isInstance)
                .map(input -> ((InputSkillContent) input).getSkill())
                .distinct()
                .toList();
        if (skills.isEmpty()) {
            return;
        }
        modelInputs.removeIf(InputSkillContent.class::isInstance);
        String skillPrompt = ReadSkillFileTool.buildSkillsSystemPrompt(skills);
        Optional<ModelInput> systemPrompt = modelInputs.stream()
                .filter(SystemPromptContent.class::isInstance)
                .findFirst();
        if (systemPrompt.isPresent()) {
            String existing = ((SystemPromptContent) systemPrompt.get()).getSystemPrompt();
            String combined = existing == null || existing.isBlank() ? skillPrompt : existing + "\n\n" + skillPrompt;
            modelInputs.set(modelInputs.indexOf(systemPrompt.get()), new SystemPromptContent(combined));
        } else {
            modelInputs.add(0, new SystemPromptContent(skillPrompt));
        }
        attachSkillTool(skills);
    }

    /**
     * Attaches a skill-file tool that serves the given skills and the skills already served by one attached to this
     * request. The tool is replaced rather than changed, as copies of this request share the tool instance.
     */
    private void attachSkillTool(List<SkillData> skills) {
        boolean hasOtherSkillTool = modelInputs.stream()
                .filter(InputToolContent.class::isInstance)
                .map(input -> ((InputToolContent) input).getTool())
                .anyMatch(
                        tool -> ReadSkillFileTool.NAME.equals(tool.getName()) && !(tool instanceof ReadSkillFileTool));
        if (hasOtherSkillTool) {
            return;
        }
        Map<String, SkillData> served = new LinkedHashMap<>();
        int toolIndex = -1;
        for (int i = 0; i < modelInputs.size(); i++) {
            if (modelInputs.get(i) instanceof InputToolContent toolInput
                    && toolInput.getTool() instanceof ReadSkillFileTool skillTool) {
                skillTool.getSkills().forEach(skill -> served.put(skill.getSkillName(), skill));
                if (toolIndex < 0) {
                    toolIndex = i;
                } else {
                    modelInputs.remove(i--);
                }
            }
        }
        skills.forEach(skill -> served.put(skill.getSkillName(), skill));
        InputToolContent updatedTool = new InputToolContent(ReadSkillFileTool.forSkills(served.values()));
        if (toolIndex < 0) {
            modelInputs.add(updatedTool);
        } else {
            modelInputs.set(toolIndex, updatedTool);
        }
    }

    /**
     * The tools attached to this request. A skill's {@code allowed-tools} list names tools the skill may use without
     * asking, so it never removes a tool the caller attached.
     */
    public Map<String, Tool> getAvailableTools() {
        Map<String, Tool> tools = new LinkedHashMap<>();
        for (ModelInput input : modelInputs) {
            if (input instanceof InputToolContent toolInput && toolInput.getTool() != null) {
                tools.putIfAbsent(toolInput.getTool().getName(), toolInput.getTool());
            }
        }
        return Collections.unmodifiableMap(tools);
    }

    public @Nullable ModelResponse execute() {
        return execute(ModelRegistry.get());
    }

    public @Nullable ModelResponse execute(ModelRegistry registry) {
        // Expanded first so models are selected by what the client receives, not by the SKILLS capability
        expandSkills();
        RegisteredModel model = registry.findModelForRequest(this);
        if (model == null) {
            return null;
        }
        return execute(model);
    }

    public @Nullable ModelResponse execute(RegisteredModel model) {
        try {
            return executeOrThrow(model, ModelRequestListener.NOOP, (tool, toolCall) -> tool.callTool(toolCall));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.log(Level.WARNING, "Interrupted while executing ModelRequest", e);
            return null;
        } catch (ModelRequestException e) {
            LOGGER.log(Level.WARNING, "Failed to execute ModelRequest", e);
            return null;
        }
    }

    /**
     * Executes this request and runs only tool calls explicitly attached to it.
     * Callers in Jenkins should provide a tool executor that supplies the build's authentication and a listener that
     * writes progress to the build log.
     */
    public ModelResponse executeOrThrow(
            RegisteredModel model,
            ModelRequestListener listener,
            BiFunction<Tool, ToolCallContent, ToolCallResponseContent> toolExecutor)
            throws ModelRequestException, InterruptedException {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(listener, "listener");
        Objects.requireNonNull(toolExecutor, "toolExecutor");
        expandSkills();
        List<DecisionQuestion> questions = getDecisionQuestions();
        Set<String> duplicateNames = DecisionUtils.findDuplicateNames(questions);
        if (!duplicateNames.isEmpty()) {
            throw new ModelRequestException("Each decision question needs its own name, but more than one is named "
                    + duplicateNames.stream().map(name -> "'" + name + "'").collect(Collectors.joining(", ")));
        }
        ModelClient client = model.createClient();
        if (client == null) {
            throw new ModelRequestException("No client is available for model " + model.getModelId());
        }

        List<ModelInput> turnInputs = new ArrayList<>(modelInputs);
        List<ModelOutput> outputs = new ArrayList<>();
        Map<String, Tool> availableTools = getAvailableTools();
        int steps = 0;
        int stepLimit = getMaxSteps();
        // The conversation is filled as the request goes, so a request that fails part way still shows what was
        // exchanged until then
        record(modelInputs);
        try {
            while (true) {
                List<ModelOutput> stepOutputs = client.takeStep(model.data(), this, List.copyOf(turnInputs), listener);
                steps++;
                if (stepOutputs == null) {
                    throw new ModelRequestException("Model client returned no outputs");
                }
                outputs.addAll(stepOutputs);
                record(stepOutputs);
                if (steps >= stepLimit && stepOutputs.stream().anyMatch(ToolCallContent.class::isInstance)) {
                    throw new ModelRequestException("Model " + model.getModelId()
                            + " still wanted to call tools after " + stepLimit + " steps, which is the maximum."
                            + " Raise it with the maxSteps option of the request, or the maximum steps setting in"
                            + " the global configuration (Manage Jenkins > System), if it needs more steps.");
                }
                List<ModelInput> toolResponses = new ArrayList<>();
                for (ModelOutput output : stepOutputs) {
                    if (!(output instanceof ToolCallContent toolCall)) {
                        continue;
                    }
                    // A cancelled request must not start further tool calls, as they could still change state
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException(
                                "Request cancelled before calling tool '" + toolCall.getName() + "'");
                    }
                    Tool tool = availableTools.get(toolCall.getName());
                    ToolCallResponseContent response;
                    if (tool == null) {
                        LOGGER.warning(
                                "Rejected call to tool '" + toolCall.getName() + "' not attached to the request");
                        response = ToolCallResponseContent.error(
                                toolCall.getToolUseId(), null, "That tool is not available to this request.");
                    } else {
                        response = toolExecutor.apply(tool, toolCall);
                        if (response == null) {
                            throw new ModelRequestException("Tool executor returned no response for " + tool.getName());
                        }
                    }
                    listener.onToolResult(response);
                    record(List.of(response));
                    toolResponses.add(response);
                }
                if (toolResponses.isEmpty()) {
                    break;
                }
                turnInputs.addAll(toolResponses);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } catch (ModelRequestException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new ModelRequestException("Failed to execute request on model " + model.getModelId(), e);
        }

        Optional<ModelOutputKind<?>> missingOutput = requestedOutputs.stream()
                .filter(kind -> outputs.stream().noneMatch(kind::isKindOf))
                .findFirst();
        if (missingOutput.isPresent()) {
            throw new ModelRequestException("Model " + model.getModelId() + " did not produce requested output "
                    + missingOutput.get().type().getName());
        }
        if (!questions.isEmpty()) {
            List<DecisionAnswer> answers = outputs.stream()
                    .filter(DecisionAnswer.class::isInstance)
                    .map(DecisionAnswer.class::cast)
                    .toList();
            List<String> problems = DecisionUtils.findAnswerProblems(questions, answers);
            if (!problems.isEmpty()) {
                throw new ModelRequestException("Model " + model.getModelId()
                        + " did not answer the decision questions correctly: " + String.join("; ", problems));
            }
        }
        return new ModelResponse(outputs);
    }

    private void record(List<? extends ModelContent> content) {
        if (associatedConversation != null) {
            associatedConversation.addAllContent(content);
        }
    }
}
