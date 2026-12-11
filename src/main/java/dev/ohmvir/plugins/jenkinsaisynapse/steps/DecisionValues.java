package dev.ohmvir.plugins.jenkinsaisynapse.steps;

import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionAnswer;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionChoiceAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionScoreAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionYesNoAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ModelResponse;
import dev.ohmvir.plugins.jenkinsaisynapse.utils.DecisionUtils;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Turns decision answers into the plain, serializable values the {@code aiRequest} step returns. */
final class DecisionValues {
    private DecisionValues() {}

    /** @return Each answer in the response, keyed by question name */
    static Map<String, Object> answers(ModelResponse response) {
        Map<String, Object> answers = new LinkedHashMap<>();
        response.getDecisionAnswers().forEach((name, answer) -> answers.put(name, toMap(answer)));
        return answers;
    }

    /**
     * @return For a yes/no answer the {@code probability} of yes and whether that makes it a {@code yes}; for a choice
     *     the {@code choice}, its {@code confidence} and the {@code probabilities} of each option; for a score the
     *     {@code score}, its {@code confidence} and the {@code probabilities} of each level, as a list. Each map also
     *     has the {@code type} of the question.
     */
    static Map<String, Object> toMap(DecisionAnswer answer) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", DecisionUtils.typeName(answer));
        switch (answer) {
            case DecisionYesNoAnswerContent yesNo -> {
                map.put("probability", yesNo.getProbability());
                map.put("yes", yesNo.isYes());
            }
            case DecisionChoiceAnswerContent choice -> {
                map.put("choice", choice.getChoice());
                map.put("confidence", choice.getConfidence());
                map.put("probabilities", new LinkedHashMap<>(choice.getProbabilities()));
            }
            case DecisionScoreAnswerContent score -> {
                map.put("score", score.getScore());
                map.put("confidence", score.getConfidence());
                map.put(
                        "probabilities",
                        new ArrayList<>(score.getProbabilities().values()));
            }
            default -> {}
        }
        return map;
    }
}
