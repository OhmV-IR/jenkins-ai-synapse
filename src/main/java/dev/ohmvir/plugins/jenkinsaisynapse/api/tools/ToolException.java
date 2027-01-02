package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import java.io.Serial;

/**
 * Thrown by a tool to return a clean error to the model instead of a stack trace. Only the message is sent to the
 * model, so it should be a sentence the model can act on, for example
 * {@code "No workspace: ask for the request to run inside a node block."}.
 */
public class ToolException extends Exception {
    @Serial
    private static final long serialVersionUID = 1L;

    public ToolException(String message) {
        super(message);
    }

    public ToolException(String message, Throwable cause) {
        super(message, cause);
    }
}
