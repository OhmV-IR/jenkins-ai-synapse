package dev.ohmvir.plugins.jenkinsaisynapse.steps;

import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionChoiceQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionScoreQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.DecisionYesNoQuestionContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.ModelInput;
import hudson.Extension;
import hudson.Util;
import hudson.model.Describable;
import hudson.model.Descriptor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.Getter;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * A decision question asked with the {@code decisions} option of the {@code aiRequest} step. In a Pipeline it is
 * written as a map:
 *
 * <pre>
 * decisions: [
 *     [name: 'safe', instructions: 'Is this change safe to merge without a review?'],
 *     [name: 'risk', options: [[label: 'low', description: 'Cosmetic'], [label: 'high', description: 'Touches auth']]],
 *     [name: 'quality', levels: ['Broken', 'Needs work', 'Ready']],
 * ]
 * </pre>
 *
 * The type of question is {@code yesNo}, {@code choice} or {@code score}. It can be given with {@code type}, and
 * otherwise follows from the fields: {@code options} make a choice question, {@code levels} a score question, and
 * anything else a yes/no question.
 */
@Getter
public class AiDecision implements Describable<AiDecision> {
    public static final String YES_NO = "yesNo";
    public static final String CHOICE = "choice";
    public static final String SCORE = "score";

    private final String name;
    private @Nullable String type;
    private @Nullable String instructions;
    private @Nullable String yes;
    private @Nullable String no;
    private List<Option> options = new ArrayList<>();
    private List<String> levels = new ArrayList<>();

    /** @param name The name the answer is returned under, unique within the request */
    @DataBoundConstructor
    public AiDecision(String name) {
        String trimmed = Util.fixEmptyAndTrim(name);
        if (trimmed == null) {
            throw new IllegalArgumentException("Every decision needs a name");
        }
        this.name = trimmed;
    }

    /** One of {@code yesNo}, {@code choice} or {@code score}. By default it follows from the other fields. */
    @DataBoundSetter
    public void setType(@Nullable String type) {
        String trimmed = Util.fixEmptyAndTrim(type);
        this.type = trimmed == null ? null : normalizeType(trimmed);
    }

    /** What to decide about the request's inputs. */
    @DataBoundSetter
    public void setInstructions(@Nullable String instructions) {
        this.instructions = Util.fixEmpty(instructions);
    }

    /** For a yes/no question, what makes the answer yes. */
    @DataBoundSetter
    public void setYes(@Nullable String yes) {
        this.yes = Util.fixEmpty(yes);
    }

    /** For a yes/no question, what makes the answer no. */
    @DataBoundSetter
    public void setNo(@Nullable String no) {
        this.no = Util.fixEmpty(no);
    }

    /** For a choice question, the options to pick from, at least two. */
    @DataBoundSetter
    public void setOptions(@Nullable List<Option> options) {
        this.options = options == null ? new ArrayList<>() : new ArrayList<>(options);
    }

    /** For a score question, a description of each level of the rubric, starting at level 0, at least two. */
    @DataBoundSetter
    public void setLevels(@Nullable List<String> levels) {
        this.levels = levels == null ? new ArrayList<>() : new ArrayList<>(levels);
    }

    public List<Option> getOptions() {
        return Collections.unmodifiableList(options);
    }

    public List<String> getLevels() {
        return Collections.unmodifiableList(levels);
    }

    /** @return The type of question, given or worked out from the fields that are set */
    public String getEffectiveType() {
        if (type != null) {
            return type;
        }
        if (!options.isEmpty()) {
            return CHOICE;
        }
        if (!levels.isEmpty()) {
            return SCORE;
        }
        return YES_NO;
    }

    /**
     * @return The question to add to the request
     * @throws IllegalArgumentException If the fields do not make a valid question of its type
     */
    public ModelInput toQuestion() {
        String effectiveType = getEffectiveType();
        try {
            switch (effectiveType) {
                case YES_NO -> {
                    rejectFields(effectiveType, !options.isEmpty(), "options", !levels.isEmpty(), "levels");
                    return new DecisionYesNoQuestionContent(name, instructions, yes, no);
                }
                case CHOICE -> {
                    rejectFields(effectiveType, yes != null || no != null, "yes or no", !levels.isEmpty(), "levels");
                    Map<String, String> criteria = new LinkedHashMap<>();
                    for (Option option : options) {
                        if (option == null) {
                            throw new IllegalArgumentException("every option needs a label");
                        }
                        if (criteria.put(
                                        option.getLabel(),
                                        option.getDescription() == null ? "" : option.getDescription())
                                != null) {
                            throw new IllegalArgumentException(
                                    "the option '" + option.getLabel() + "' is listed twice");
                        }
                    }
                    return new DecisionChoiceQuestionContent(name, instructions, criteria);
                }
                case SCORE -> {
                    rejectFields(effectiveType, yes != null || no != null, "yes or no", !options.isEmpty(), "options");
                    if (levels.stream().anyMatch(level -> Util.fixEmptyAndTrim(level) == null)) {
                        throw new IllegalArgumentException("every level needs a description");
                    }
                    return new DecisionScoreQuestionContent(name, instructions, levels);
                }
                default -> throw new IllegalStateException("Unknown decision type " + effectiveType);
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Decision '" + name + "': " + lowerFirst(e.getMessage()), e);
        }
    }

    private static void rejectFields(
            String type, boolean firstSet, String firstField, boolean secondSet, String secondField) {
        if (firstSet || secondSet) {
            throw new IllegalArgumentException(
                    (firstSet ? firstField : secondField) + " cannot be used with a " + type + " question");
        }
    }

    private static String lowerFirst(@Nullable String message) {
        if (message == null || message.isEmpty()) {
            return "invalid question";
        }
        return Character.toLowerCase(message.charAt(0)) + message.substring(1);
    }

    static String normalizeType(String type) {
        String key = type.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
        return switch (key) {
            case "yesno" -> YES_NO;
            case "choice" -> CHOICE;
            case "score" -> SCORE;
            default ->
                throw new IllegalArgumentException(
                        "Unknown decision type '" + type + "'. Use one of: " + YES_NO + ", " + CHOICE + ", " + SCORE);
        };
    }

    /** An option of a choice question. */
    @Getter
    public static class Option implements Describable<Option> {
        private final String label;
        private @Nullable String description;

        /** @param label The label the answer picks */
        @DataBoundConstructor
        public Option(String label) {
            String trimmed = Util.fixEmptyAndTrim(label);
            if (trimmed == null) {
                throw new IllegalArgumentException("Every option needs a label");
            }
            this.label = trimmed;
        }

        /** What the option means, for the model to judge by. */
        @DataBoundSetter
        public void setDescription(@Nullable String description) {
            this.description = Util.fixEmpty(description);
        }

        @Extension
        public static class DescriptorImpl extends Descriptor<Option> {
            @Override
            public @NonNull String getDisplayName() {
                return "Decision option";
            }
        }
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<AiDecision> {
        @Override
        public @NonNull String getDisplayName() {
            return "Decision";
        }
    }
}
