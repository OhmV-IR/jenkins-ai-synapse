package dev.ohmvir.plugins.jenkinsaisynapse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.ohmvir.plugins.jenkinsaisynapse.api.ConversationEntry;
import dev.ohmvir.plugins.jenkinsaisynapse.api.client.ModelClient;
import dev.ohmvir.plugins.jenkinsaisynapse.api.client.ModelRequestException;
import dev.ohmvir.plugins.jenkinsaisynapse.api.client.ModelRequestListener;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionChoiceQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionScoreQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionYesNoQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.InputTextContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.ModelRequest;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.ModelCapability;
import dev.ohmvir.plugins.jenkinsaisynapse.api.models.RegisteredModel;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionChoiceAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionScoreAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionYesNoAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ModelOutput;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ModelResponse;
import dev.ohmvir.plugins.jenkinsaisynapse.utils.DecisionUtils;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

public class DecisionRequestTest {
    private static Map<String, String> riskOptions() {
        Map<String, String> options = new LinkedHashMap<>();
        options.put("low", "Cosmetic");
        options.put("high", "Touches authentication");
        return options;
    }

    private static ModelRequest decisionRequest() {
        ModelRequest request = new ModelRequest();
        request.addInput(new InputTextContent("diff --git a/README.md b/README.md"));
        request.addInput(new DecisionYesNoQuestionContent("safe", "Is this change safe to merge?"));
        request.addInput(new DecisionChoiceQuestionContent("risk", null, riskOptions()));
        request.addInput(new DecisionScoreQuestionContent("quality", null, List.of("Broken", "Needs work", "Ready")));
        return request;
    }

    private static final List<ModelOutput> GOOD_ANSWERS = List.of(
            new DecisionYesNoAnswerContent("safe", 0.9),
            new DecisionChoiceAnswerContent("risk", "low", 0.8, Map.of("low", 0.9, "high", 0.1)),
            new DecisionScoreAnswerContent("quality", 1.8, 0.6, Map.of(0, 0.05, 1, 0.1, 2, 0.85)));

    private static ModelResponse execute(ModelRequest request, List<ModelOutput> answers) throws Exception {
        RegisteredModel model =
                TestModels.registered("decider", (data, modelRequest, inputs) -> answers, ModelCapability.DECISIONS);
        return request.executeOrThrow(model, ModelRequestListener.NOOP, (tool, toolCall) -> tool.callTool(toolCall));
    }

    @Test
    public void requestListsItsQuestionsAndNeedsADecisionModel() {
        ModelRequest request = decisionRequest();
        assertEquals(
                List.of("safe", "risk", "quality"),
                request.getDecisionQuestions().stream()
                        .map(question -> question.getName())
                        .toList());
        assertEquals(Set.of(ModelCapability.DECISIONS), request.getRequiredCapabilities());
    }

    @Test
    public void answersAreReturnedByQuestionName() throws Exception {
        ModelResponse response = execute(decisionRequest(), GOOD_ANSWERS);
        assertEquals(
                List.of("safe", "risk", "quality"),
                List.copyOf(response.getDecisionAnswers().keySet()));
        DecisionYesNoAnswerContent safe = response.getDecisionAnswer("safe", DecisionYesNoAnswerContent.class);
        assertNotNull(safe);
        assertTrue(safe.isYes());
        assertEquals(
                "low",
                response.getDecisionAnswer("risk", DecisionChoiceAnswerContent.class)
                        .getChoice());
        assertNull(response.getDecisionAnswer("risk", DecisionYesNoAnswerContent.class));
        assertNull(response.getDecisionAnswer("missing", DecisionYesNoAnswerContent.class));
    }

    @Test
    public void unansweredQuestionsFailTheRequest() {
        ModelRequestException e =
                assertThrows(ModelRequestException.class, () -> execute(decisionRequest(), GOOD_ANSWERS.subList(0, 2)));
        assertTrue(e.getMessage().contains("question 'quality' was not answered"), e.getMessage());
    }

    @Test
    public void answersThatDoNotFitTheirQuestionFailTheRequest() {
        List<ModelOutput> answers = List.of(
                new DecisionChoiceAnswerContent("safe", "yes", 0.8, Map.of("yes", 0.9, "no", 0.1)),
                new DecisionChoiceAnswerContent("risk", "medium", 0.8, Map.of("medium", 1.0)),
                new DecisionScoreAnswerContent("quality", 1, 0.6, Map.of(0, 0.5, 1, 0.5)),
                new DecisionYesNoAnswerContent("other", 0.5));
        ModelRequestException e = assertThrows(ModelRequestException.class, () -> execute(decisionRequest(), answers));
        assertTrue(
                e.getMessage().contains("question 'safe' is a yesNo question, but was answered as a choice question"),
                e.getMessage());
        assertTrue(e.getMessage().contains("'medium', which is not one of its options low, high"), e.getMessage());
        assertTrue(e.getMessage().contains("question 'quality' has 3 levels"), e.getMessage());
        assertTrue(e.getMessage().contains("there is an answer to 'other', which was not asked"), e.getMessage());
    }

    @Test
    public void questionsWithTheSameNameAreRejectedBeforeTheModelIsCalled() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ModelClient client = (data, request, inputs) -> {
            calls.incrementAndGet();
            return List.of();
        };
        ModelRequest request = decisionRequest();
        request.addInput(new DecisionYesNoQuestionContent("safe", "Is it really safe?"));
        RegisteredModel model = TestModels.registered("decider", client, ModelCapability.DECISIONS);
        ModelRequestException e = assertThrows(
                ModelRequestException.class,
                () -> request.executeOrThrow(model, ModelRequestListener.NOOP, (tool, toolCall) -> null));
        assertTrue(e.getMessage().contains("'safe'"), e.getMessage());
        assertEquals(0, calls.get());
    }

    @Test
    public void questionsAndAnswersAreRecordedAsText() {
        ConversationEntry question = ConversationEntry.from(
                new DecisionYesNoQuestionContent("safe", "Is it safe?", "It merges cleanly", null));
        assertEquals("safe (yesNo): Is it safe?\nyes: It merges cleanly", question.getText());
        assertEquals("input", question.getDirection());

        ConversationEntry score = ConversationEntry.from(GOOD_ANSWERS.get(2));
        assertEquals(
                "quality: score 1.80 of 2 (confidence 0.60; level 0 0.05, level 1 0.10, level 2 0.85)",
                score.getText());
        assertEquals("output", score.getDirection());
        assertEquals("safe: yes (probability of yes 0.90)", DecisionUtils.describeAnswer((DecisionYesNoAnswerContent)
                GOOD_ANSWERS.get(0)));
    }
}
