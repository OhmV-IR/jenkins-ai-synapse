package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What a {@link ToolCallGate} decided about a tool call: {@link #allow()} it, or {@link #deny(String)} it with a reason
 * that is sent to the model. A gate that needs a person to decide blocks in {@link ToolCallGate#check} until they do.
 */
public final class GateResult {
    /** Lets the call go ahead. */
    public static final GateResult ALLOW = new GateResult(true, null);

    private final boolean allowed;
    private final @Nullable String reason;

    private GateResult(boolean allowed, @Nullable String reason) {
        this.allowed = allowed;
        this.reason = reason;
    }

    /** @return {@link #ALLOW} */
    public static GateResult allow() {
        return ALLOW;
    }

    /**
     * @param reason Why the call may not run, sent to the model so that it can try something else
     */
    public static GateResult deny(String reason) {
        return new GateResult(false, Objects.requireNonNull(reason, "reason"));
    }

    public boolean isAllowed() {
        return allowed;
    }

    public boolean isDenied() {
        return !allowed;
    }

    /** @return The reason of a denial, null when allowed */
    public @Nullable String getReason() {
        return reason;
    }

    @Override
    public String toString() {
        return allowed ? "ALLOW" : "DENY(" + reason + ")";
    }
}
