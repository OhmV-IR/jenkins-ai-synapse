package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import java.util.Collection;
import java.util.List;

/**
 * Keeps secret values out of what the model, the build log and the recorded conversation see. A tool calls
 * {@link #addSecret(String)} for every credential value it binds, before it uses the value, and the values are then
 * replaced with {@link #MASK} in tool results, in the build log lines written through {@link ToolContext#log(String)}
 * and {@link ToolProcess}, and in the conversation recorded on the build.
 */
public interface SecretMasker {
    /** What a secret is replaced with. */
    String MASK = "****";

    /**
     * Adds a value to mask from now on. Blank values are ignored, as masking them would mangle all text.
     */
    void addSecret(String value);

    /**
     * @return The text with every known secret replaced by {@link #MASK}, or {@code null} for {@code null}
     */
    String mask(String text);

    /**
     * @return A new masker that knows no secrets yet
     */
    static SecretMasker create() {
        return new DefaultSecretMasker(List.of());
    }

    /**
     * @param secrets The values to mask from the start
     * @return A new masker that knows these secrets
     */
    static SecretMasker create(Collection<String> secrets) {
        return new DefaultSecretMasker(secrets);
    }
}
