package dev.ohmvir.plugins.jenkinsaisynapse.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionChoiceQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionScoreQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionYesNoQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionChoiceAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionScoreAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionYesNoAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ModelResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

public class AiDecisionTest {
    private static AiDecision.Option option(String label, String description) {
        AiDecision.Option option = new AiDecision.Option(label);
        option.setDescription(description);
        return option;
    }

    @Test
    public void typeFollowsFromTheFields() {
        AiDecision yesNo = new AiDecision("safe");
        yesNo.setInstructions("Is it safe?");
        DecisionYesNoQuestionContent yesNoQuestion =
                assertInstanceOf(DecisionYesNoQuestionContent.class, yesNo.toQuestion());
        assertEquals("Is it safe?", yesNoQuestion.getInstructions());

        AiDecision choice = new AiDecision("risk");
        choice.setOptions(List.of(option("low", "Cosmetic"), new AiDecision.Option("high")));
        DecisionChoiceQuestionContent choiceQuestion =
                assertInstanceOf(DecisionChoiceQuestionContent.class, choice.toQuestion());
        assertEquals(
                List.of("low", "high"), List.copyOf(choiceQuestion.getCriteria().keySet()));
        assertEquals("Cosmetic", choiceQuestion.getCriteria().get("low"));

        AiDecision score = new AiDecision("quality");
        score.setLevels(List.of("Broken", "Ready"));
        assertInstanceOf(DecisionScoreQuestionContent.class, score.toQuestion());
    }

    @Test
    public void typeCanBeGivenInSeveralSpellings() {
        AiDecision decision = new AiDecision("safe");
        decision.setType("yes_no");
        assertEquals(AiDecision.YES_NO, decision.getType());
        decision.setType("Choice");
        assertEquals(AiDecision.CHOICE, decision.getType());
        assertThrows(IllegalArgumentException.class, () -> decision.setType("maybe"));
    }

    @Test
    public void invalidDecisionsAreRejectedWithTheirName() {
        assertThrows(IllegalArgumentException.class, () -> new AiDecision(" "));
        AiDecision noInstructions = new AiDecision("safe");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, noInstructions::toQuestion);
        assertTrue(e.getMessage().startsWith("Decision 'safe': "), e.getMessage());

        AiDecision oneOption = new AiDecision("risk");
        oneOption.setType("choice");
        oneOption.setOptions(List.of(new AiDecision.Option("low")));
        assertThrows(IllegalArgumentException.class, oneOption::toQuestion);

        AiDecision repeatedOption = new AiDecision("risk");
        repeatedOption.setOptions(List.of(new AiDecision.Option("low"), new AiDecision.Option("low")));
        assertThrows(IllegalArgumentException.class, repeatedOption::toQuestion);

        AiDecision mixed = new AiDecision("quality");
        mixed.setLevels(List.of("Broken", "Ready"));
        mixed.setYes("It works");
        assertThrows(IllegalArgumentException.class, mixed::toQuestion);
    }

    @Test
    public void stepRejectsDecisionsWithTheSameName() {
        AiRequestStep step = new AiRequestStep("diff");
        AiDecision first = new AiDecision("safe");
        first.setInstructions("Is it safe?");
        AiDecision second = new AiDecision("safe");
        second.setInstructions("Is it really safe?");
        assertThrows(IllegalArgumentException.class, () -> step.setDecisions(List.of(first, second)));
        assertThrows(IllegalArgumentException.class, () -> step.setDecisions(List.of(new AiDecision("safe"))));
    }

    @Test
    public void answersBecomePlainValues() {
        ModelResponse response = new ModelResponse(List.of(
                new DecisionYesNoAnswerContent("safe", 0.25),
                new DecisionChoiceAnswerContent("risk", "high", 0.7, Map.of("high", 0.8, "low", 0.2)),
                new DecisionScoreAnswerContent("quality", 0.5, 0.3, Map.of(0, 0.5, 1, 0.5))));
        Map<String, Object> answers = DecisionValues.answers(response);
        assertEquals(Map.of("type", "yesNo", "probability", 0.25, "yes", false), answers.get("safe"));
        assertEquals(
                Map.of(
                        "type",
                        "choice",
                        "choice",
                        "high",
                        "confidence",
                        0.7,
                        "probabilities",
                        Map.of("high", 0.8, "low", 0.2)),
                answers.get("risk"));
        assertEquals(
                Map.of("type", "score", "score", 0.5, "confidence", 0.3, "probabilities", List.of(0.5, 0.5)),
                answers.get("quality"));
    }
}
