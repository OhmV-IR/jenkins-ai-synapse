package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import hudson.util.StreamTaskListener;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

public class SecretMaskerTest {
    @Test
    public void masksKnownSecrets() {
        SecretMasker masker = SecretMasker.create(List.of("s3cret"));
        assertEquals("token=****, again ****", masker.mask("token=s3cret, again s3cret"));
        assertEquals("nothing here", masker.mask("nothing here"));
    }

    @Test
    public void masksSecretsAddedLater() {
        SecretMasker masker = SecretMasker.create();
        assertEquals("abc-123", masker.mask("abc-123"));
        masker.addSecret("123");
        assertEquals("abc-****", masker.mask("abc-123"));
    }

    @Test
    public void masksTheLongestSecretFirst() {
        DefaultSecretMasker masker = new DefaultSecretMasker(List.of("pass", "password123"));
        assertEquals("****", masker.mask("password123"));
        assertEquals(List.of("password123", "pass"), masker.getSecrets());
    }

    @Test
    public void ignoresBlankSecretsAndNullText() {
        SecretMasker masker = SecretMasker.create();
        masker.addSecret("");
        masker.addSecret("   ");
        masker.addSecret(null);
        assertEquals("a b", masker.mask("a b"));
        assertNull(masker.mask(null));
    }

    @Test
    public void contextLogIsMasked() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        StreamTaskListener listener = new StreamTaskListener(bytes, StandardCharsets.UTF_8);
        ToolContext context = ToolContext.builder().listener(listener).build().forTool("demo");
        context.masker().addSecret("hunter2");
        context.log("logging in with hunter2");
        listener.getLogger().flush();
        assertEquals(
                "[AI tool demo] logging in with ****" + System.lineSeparator(),
                bytes.toString(StandardCharsets.UTF_8));
    }
}
