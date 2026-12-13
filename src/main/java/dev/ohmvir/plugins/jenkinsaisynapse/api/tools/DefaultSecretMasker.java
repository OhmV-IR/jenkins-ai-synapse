package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The {@link SecretMasker} used for requests: a thread safe set of values, masked longest first so that a secret that
 * contains another one is masked as a whole. Create one with {@link SecretMasker#create(Collection)}.
 */
public final class DefaultSecretMasker implements SecretMasker {
    private final Set<String> secrets = new LinkedHashSet<>();
    /** The secrets sorted longest first, rebuilt when a secret is added. */
    private volatile List<String> sorted = List.of();

    public DefaultSecretMasker(Collection<String> secrets) {
        for (String secret : secrets) {
            addSecret(secret);
        }
    }

    @Override
    public synchronized void addSecret(@Nullable String value) {
        if (value == null || value.isBlank() || !secrets.add(value)) {
            return;
        }
        List<String> copy = new ArrayList<>(secrets);
        copy.sort(Comparator.comparingInt(String::length).reversed());
        sorted = List.copyOf(copy);
    }

    @Override
    public @Nullable String mask(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = text;
        for (String secret : sorted) {
            masked = masked.replace(secret, MASK);
        }
        return masked;
    }

    /**
     * @return The secrets known now, longest first
     */
    public List<String> getSecrets() {
        return sorted;
    }
}
