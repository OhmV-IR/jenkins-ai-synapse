package dev.ohmvir.plugins.jenkinsaisynapse.utils;

import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionChoiceQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionQuestion;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionScoreQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionYesNoQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionAnswer;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionChoiceAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionScoreAnswerContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.DecisionYesNoAnswerContent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

public class DecisionUtils {
    /**
     * Validates the name a decision question is asked and answered under.
     * @param name The question name
     * @return The validated name
     * @throws IllegalArgumentException If the name is missing or blank
     */
    public static String requireQuestionName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Decision question name is required");
        }
        return name;
    }

    /**
     * Validates that a value is a probability or confidence, ie a finite number from 0 to 1.
     * @param value The value to validate
     * @param field The name of the field the value is for, used in the error message
     * @return The validated value
     * @throws IllegalArgumentException If the value is not finite or is outside 0 to 1
     */
    public static double requireProbability(double value, String field) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException(field + " must be a probability from 0 to 1, got: " + value);
        }
        return value;
    }

    /**
     * Validates every probability in a distribution over a decision's options or levels.
     * @param probabilities The distribution to validate
     * @param field The name of the field the distribution is for, used in the error message
     * @return The validated distribution
     * @throws IllegalArgumentException If the distribution is missing, empty or has a value that is not a probability
     */
    public static <K> Map<K, Double> requireProbabilities(Map<K, Double> probabilities, String field) {
        if (probabilities == null || probabilities.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be empty");
        }
        probabilities.forEach((key, probability) -> {
            if (probability == null) {
                throw new IllegalArgumentException(field + " has no probability for " + key);
            }
            requireProbability(probability, field + "[" + key + "]");
        });
        return probabilities;
    }

    /**
     * @param questions The decision questions of a request
     * @return The names used by more than one of the questions, in the order they first appear
     */
    public static Set<String> findDuplicateNames(List<? extends DecisionQuestion> questions) {
        Set<String> seen = new LinkedHashSet<>();
        Set<String> duplicates = new LinkedHashSet<>();
        for (DecisionQuestion question : questions) {
            if (!seen.add(question.getName())) {
                duplicates.add(question.getName());
            }
        }
        return duplicates;
    }

    /**
     * Checks a model's answers against the questions it was asked. Every question must be answered exactly once, with
     * the answer type that matches the question type, a choice must be one of the question's options, and a score must
     * give a probability for each of the question's levels. Model clients translate answers from the provider's wire
     * format, so this catches a client that gets the mapping wrong before a build acts on its answers.
     *
     * @param questions The decision questions of the request
     * @param answers The decision answers the model produced
     * @return A description of each problem found, empty if the answers match the questions
     */
    public static List<String> findAnswerProblems(
            List<? extends DecisionQuestion> questions, List<? extends DecisionAnswer> answers) {
        List<String> problems = new ArrayList<>();
        Map<String, List<DecisionAnswer>> answersByName = new LinkedHashMap<>();
        for (DecisionAnswer answer : answers) {
            answersByName
                    .computeIfAbsent(answer.getQuestionName(), name -> new ArrayList<>())
                    .add(answer);
        }
        Set<String> asked = new LinkedHashSet<>();
        for (DecisionQuestion question : questions) {
            String name = question.getName();
            if (!asked.add(name)) {
                continue;
            }
            List<DecisionAnswer> questionAnswers = answersByName.getOrDefault(name, List.of());
            if (questionAnswers.isEmpty()) {
                problems.add("question '" + name + "' was not answered");
            } else if (questionAnswers.size() > 1) {
                problems.add("question '" + name + "' was answered " + questionAnswers.size() + " times");
            } else {
                String problem = checkAnswer(question, questionAnswers.getFirst());
                if (problem != null) {
                    problems.add(problem);
                }
            }
        }
        answersByName.keySet().stream()
                .filter(name -> !asked.contains(name))
                .forEach(name -> problems.add("there is an answer to '" + name + "', which was not asked"));
        return problems;
    }

    private static @Nullable String checkAnswer(DecisionQuestion question, DecisionAnswer answer) {
        String name = question.getName();
        switch (question) {
            case DecisionYesNoQuestionContent ignored -> {
                if (!(answer instanceof DecisionYesNoAnswerContent)) {
                    return wrongAnswerType(question, answer);
                }
            }
            case DecisionChoiceQuestionContent choiceQuestion -> {
                if (!(answer instanceof DecisionChoiceAnswerContent choiceAnswer)) {
                    return wrongAnswerType(question, answer);
                }
                Set<String> options = choiceQuestion.getCriteria().keySet();
                if (!options.contains(choiceAnswer.getChoice())) {
                    return "the answer to question '" + name + "' is '" + choiceAnswer.getChoice()
                            + "', which is not one of its options " + String.join(", ", options);
                }
                List<String> unknown = choiceAnswer.getProbabilities().keySet().stream()
                        .filter(label -> !options.contains(label))
                        .toList();
                if (!unknown.isEmpty()) {
                    return "the answer to question '" + name + "' gives probabilities for options it does not have: "
                            + String.join(", ", unknown);
                }
            }
            case DecisionScoreQuestionContent scoreQuestion -> {
                if (!(answer instanceof DecisionScoreAnswerContent scoreAnswer)) {
                    return wrongAnswerType(question, answer);
                }
                int levels = scoreQuestion.getLevels().size();
                int answered = scoreAnswer.getProbabilities().size();
                if (answered != levels) {
                    return "question '" + name + "' has " + levels + " levels, but its answer gives probabilities for "
                            + answered;
                }
            }
            default -> {
                // A question type from another plugin, which this plugin cannot check
            }
        }
        return null;
    }

    private static String wrongAnswerType(DecisionQuestion question, DecisionAnswer answer) {
        return "question '" + question.getName() + "' is a " + typeName(question) + " question, but was answered as a "
                + typeName(answer) + " question";
    }

    /** @return The name of the type of a question or answer, as the {@code aiRequest} step uses it */
    public static String typeName(Object questionOrAnswer) {
        return switch (questionOrAnswer) {
            case DecisionYesNoQuestionContent ignored -> "yesNo";
            case DecisionYesNoAnswerContent ignored -> "yesNo";
            case DecisionChoiceQuestionContent ignored -> "choice";
            case DecisionChoiceAnswerContent ignored -> "choice";
            case DecisionScoreQuestionContent ignored -> "score";
            case DecisionScoreAnswerContent ignored -> "score";
            default -> questionOrAnswer.getClass().getSimpleName();
        };
    }

    /** @return A readable description of a question, for build logs and recorded conversations */
    public static String describeQuestion(DecisionQuestion question) {
        StringBuilder text = new StringBuilder(question.getName())
                .append(" (")
                .append(typeName(question))
                .append(")");
        if (question.getInstructions() != null) {
            text.append(": ").append(question.getInstructions());
        }
        switch (question) {
            case DecisionYesNoQuestionContent yesNo -> {
                if (yesNo.getTrueCriteria() != null) {
                    text.append("\nyes: ").append(yesNo.getTrueCriteria());
                }
                if (yesNo.getFalseCriteria() != null) {
                    text.append("\nno: ").append(yesNo.getFalseCriteria());
                }
            }
            case DecisionChoiceQuestionContent choice ->
                choice.getCriteria()
                        .forEach((label, description) -> text.append("\n")
                                .append(label)
                                .append(description == null || description.isBlank() ? "" : ": " + description));
            case DecisionScoreQuestionContent score -> {
                List<String> levels = score.getLevels();
                for (int level = 0; level < levels.size(); level++) {
                    text.append("\n").append(level).append(": ").append(levels.get(level));
                }
            }
            default -> {}
        }
        return text.toString();
    }

    /** @return A readable one-line description of an answer, for build logs and recorded conversations */
    public static String describeAnswer(DecisionAnswer answer) {
        String name = answer.getQuestionName();
        return switch (answer) {
            case DecisionYesNoAnswerContent yesNo ->
                name + ": " + (yesNo.isYes() ? "yes" : "no") + " (probability of yes " + format(yesNo.getProbability())
                        + ")";
            case DecisionChoiceAnswerContent choice ->
                name + ": " + choice.getChoice() + " (confidence " + format(choice.getConfidence()) + "; "
                        + choice.getProbabilities().entrySet().stream()
                                .map(entry -> entry.getKey() + " " + format(entry.getValue()))
                                .collect(Collectors.joining(", "))
                        + ")";
            case DecisionScoreAnswerContent score ->
                name + ": score " + format(score.getScore()) + " of "
                        + (score.getProbabilities().size() - 1)
                        + " (confidence " + format(score.getConfidence()) + "; "
                        + score.getProbabilities().entrySet().stream()
                                .map(entry -> "level " + entry.getKey() + " " + format(entry.getValue()))
                                .collect(Collectors.joining(", "))
                        + ")";
            default -> name + ": " + answer;
        };
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }
}
