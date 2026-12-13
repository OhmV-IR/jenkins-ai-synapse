package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent;
import hudson.ExtensionList;
import hudson.ExtensionPoint;

/**
 * A hook that can stop or pause a tool call, so that an administrator can say "these tools need a person's yes" or
 * "these tools never run as SYSTEM" without trusting the model to ask first. Register an implementation with
 * {@link hudson.Extension}. Every gate is consulted before every tool call made by an {@code aiRequest} step or the
 * freestyle build step, in extension order; the first denial wins and its reason is sent back to the model, and the
 * build carries on.
 *
 * <p>Gates run on the request's thread with the build's authentication (the same one the tool runs with). A gate that
 * throws an unchecked exception denies the call.
 */
public abstract class ToolCallGate implements ExtensionPoint {
    /**
     * Called before every tool call. Return ALLOW, DENY(reason), or block until a person decides.
     *
     * @param tool The tool the model called
     * @param call The call, with the model's arguments
     * @param context The calling build
     * @return {@link GateResult#allow()} or {@link GateResult#deny(String)}
     * @throws InterruptedException If the build is aborted while the gate waits
     */
    public abstract GateResult check(Tool tool, ToolCallContent call, ToolContext context)
            throws InterruptedException;

    /** @return All registered gates, in extension order. */
    public static ExtensionList<ToolCallGate> all() {
        return ExtensionList.lookup(ToolCallGate.class);
    }
}
