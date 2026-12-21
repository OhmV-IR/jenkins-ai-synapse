package dev.ohmvir.plugins.jenkinsaisynapse.api.output;

import java.util.*;
import java.util.stream.Collectors;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

public class ModelResponse {
    private @Getter final List<ModelOutput> outputs;

    public ModelResponse(List<ModelOutput> outputs) {
        this.outputs = List.copyOf(outputs);
    }

    public String getText() {
        return getOutputs(OutputTextContent.class).stream()
                .map(OutputTextContent::getText)
                .filter(Objects::nonNull)
                .collect(Collectors.joining("\n"));
    }

    public <T extends ModelOutput> List<T> getOutputs(Class<T> outputType) {
        return outputs.stream()
                .filter(outputType::isInstance)
                .map(outputType::cast)
                .toList();
    }

    /**
     * @return The answers to the request's decision questions, keyed by question name, in the order the model gave
     *     them
     */
    public Map<String, DecisionAnswer> getDecisionAnswers() {
        Map<String, DecisionAnswer> answers = new LinkedHashMap<>();
        for (ModelOutput output : outputs) {
            if (output instanceof DecisionAnswer answer) {
                answers.putIfAbsent(answer.getQuestionName(), answer);
            }
        }
        return Collections.unmodifiableMap(answers);
    }

    /**
     * @param questionName The name of the decision question
     * @param answerType The type of answer the question takes, such as {@link DecisionYesNoAnswerContent}
     * @return The answer to the question, or null if the model gave no answer of that type to it
     */
    public <T extends DecisionAnswer> @Nullable T getDecisionAnswer(String questionName, Class<T> answerType) {
        DecisionAnswer answer = getDecisionAnswers().get(questionName);
        return answerType.isInstance(answer) ? answerType.cast(answer) : null;
    }
}
