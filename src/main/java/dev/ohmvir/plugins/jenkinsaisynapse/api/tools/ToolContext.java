package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import hudson.EnvVars;
import hudson.FilePath;
import hudson.Launcher;
import hudson.model.Computer;
import hudson.model.Run;
import hudson.model.TaskListener;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import jenkins.model.Jenkins;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;

/**
 * Everything a tool may need about the build that made the request. A tool method receives it when its first
 * parameter is a {@code ToolContext}, see {@link Tool}.
 *
 * <p>The parts that don't exist are {@code null}: there is no workspace, launcher or computer outside a
 * {@code node} block, and no run when a request is executed outside a build. Use {@link #requireWorkspace()},
 * {@link #requireLauncher()} and {@link #requireRun()} to get them or fail with a message the model can act on.
 *
 * <p>Never serialized: it holds a {@link Launcher} and a {@link FilePath}, which must never be saved in
 * {@code build.xml}. Don't keep it in a field of anything that is saved, and don't use it after the tool call returns.
 */
public final class ToolContext {
    private final @Nullable Run<?, ?> run;
    private final @Nullable FilePath workspace;
    private final @Nullable Launcher launcher;
    private final @Nullable EnvVars environment;
    private final @Nullable Computer computer;
    private final TaskListener listener;
    private final Authentication authentication;
    private final SecretMasker masker;
    private final UUID conversationId;
    private final Map<String, Object> attributes;
    /** The tool the context was handed to, for {@link #log(String)}. */
    private final @Nullable String toolName;

    private ToolContext(Builder builder, @Nullable String toolName, Map<String, Object> attributes) {
        this.run = builder.run;
        this.workspace = builder.workspace;
        this.launcher = builder.launcher;
        this.environment = builder.environment;
        this.computer = builder.computer;
        this.listener = builder.listener == null ? TaskListener.NULL : builder.listener;
        this.authentication =
                builder.authentication == null ? Jenkins.getAuthentication2() : builder.authentication;
        this.masker = builder.masker == null ? SecretMasker.create() : builder.masker;
        this.conversationId = builder.conversationId == null ? UUID.randomUUID() : builder.conversationId;
        this.attributes = attributes;
        this.toolName = toolName;
    }

    /**
     * @return A context with no build, for callers that have none, such as unit tests and
     *     {@link Tool#callTool(dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent)}. It logs nowhere and
     *     runs as the current thread's authentication.
     */
    public static ToolContext none() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * @return A copy of this context that names the tool in {@link #log(String)}. It shares the attributes and the
     *     masker with this context.
     */
    public ToolContext forTool(String name) {
        Builder builder = toBuilder();
        return new ToolContext(builder, name, attributes);
    }

    /**
     * @return A builder holding the parts of this context, with fresh attributes.
     */
    public Builder toBuilder() {
        Builder builder = new Builder();
        builder.run = run;
        builder.workspace = workspace;
        builder.launcher = launcher;
        builder.environment = environment;
        builder.computer = computer;
        builder.listener = listener;
        builder.authentication = authentication;
        builder.masker = masker;
        builder.conversationId = conversationId;
        return builder;
    }

    /** @return The build that made the request, or null outside a build. */
    public @Nullable Run<?, ?> run() {
        return run;
    }

    /** @return The build's workspace, or null outside a {@code node} block. */
    public @Nullable FilePath workspace() {
        return workspace;
    }

    /** @return A launcher for the node the workspace is on, or null outside a {@code node} block. */
    public @Nullable Launcher launcher() {
        return launcher;
    }

    /** @return The build's environment, already expanded, or null if the caller has none. */
    public @Nullable EnvVars environment() {
        return environment;
    }

    /** Same as {@link #environment()}. */
    public @Nullable EnvVars env() {
        return environment;
    }

    /** @return The agent (or the built-in node) the workspace is on, or null outside a {@code node} block. */
    public @Nullable Computer computer() {
        return computer;
    }

    /** @return The build log, {@link TaskListener#NULL} when there is none. */
    public TaskListener listener() {
        return listener;
    }

    /** @return What the tool runs as: the build's authentication. */
    public Authentication authentication() {
        return authentication;
    }

    /** @return The masker of the request. Add every credential value a tool binds to it. */
    public SecretMasker masker() {
        return masker;
    }

    /** @return The id of the conversation that is recorded on the build for this request. */
    public UUID conversationId() {
        return conversationId;
    }

    /**
     * @return Values kept for the length of one request and shared by all its tool calls, for counters such as
     *     "builds triggered so far". Thread safe. Keys should start with the plugin's name to avoid clashes.
     */
    public Map<String, Object> attributes() {
        return attributes;
    }

    /** @return The name of the tool this context was handed to, if any. */
    public @Nullable String toolName() {
        return toolName;
    }

    // JavaBean style getters, for Groovy and Jelly

    public @Nullable Run<?, ?> getRun() {
        return run;
    }

    public @Nullable FilePath getWorkspace() {
        return workspace;
    }

    public @Nullable Launcher getLauncher() {
        return launcher;
    }

    public @Nullable EnvVars getEnvironment() {
        return environment;
    }

    public @Nullable Computer getComputer() {
        return computer;
    }

    public TaskListener getListener() {
        return listener;
    }

    public Authentication getAuthentication() {
        return authentication;
    }

    public SecretMasker getMasker() {
        return masker;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    /**
     * @return The workspace
     * @throws ToolException If the request runs outside a {@code node} block
     */
    public FilePath requireWorkspace() throws ToolException {
        if (workspace == null) {
            throw new ToolException("No workspace: this tool needs the request to run inside a node block of the"
                    + " build. Tell the user it must be called with aiRequest inside node { }.");
        }
        return workspace;
    }

    /**
     * @return The launcher for the workspace's node
     * @throws ToolException If the request runs outside a {@code node} block
     */
    public Launcher requireLauncher() throws ToolException {
        if (launcher == null) {
            throw new ToolException("No agent to run on: this tool needs the request to run inside a node block of"
                    + " the build. Tell the user it must be called with aiRequest inside node { }.");
        }
        return launcher;
    }

    /**
     * @return The build that made the request
     * @throws ToolException If the request was not made by a build
     */
    public Run<?, ?> requireRun() throws ToolException {
        if (run == null) {
            throw new ToolException("No build: this tool only works in requests made by a Jenkins build.");
        }
        return run;
    }

    /**
     * Prints {@code [AI tool <name>] <message>} to the build log, with secrets masked.
     */
    public void log(String message) {
        String prefix = toolName == null ? "[AI tool] " : "[AI tool " + toolName + "] ";
        listener.getLogger().println(masker.mask(prefix + message));
    }

    /**
     * Builds a {@link ToolContext}. Every part is optional: the listener defaults to {@link TaskListener#NULL}, the
     * authentication to the current thread's, the masker to an empty one and the conversation id to a random one.
     */
    public static final class Builder {
        private @Nullable Run<?, ?> run;
        private @Nullable FilePath workspace;
        private @Nullable Launcher launcher;
        private @Nullable EnvVars environment;
        private @Nullable Computer computer;
        private @Nullable TaskListener listener;
        private @Nullable Authentication authentication;
        private @Nullable SecretMasker masker;
        private @Nullable UUID conversationId;
        private final Map<String, Object> attributes = new ConcurrentHashMap<>();

        private Builder() {}

        public Builder run(@Nullable Run<?, ?> run) {
            this.run = run;
            return this;
        }

        public Builder workspace(@Nullable FilePath workspace) {
            this.workspace = workspace;
            return this;
        }

        public Builder launcher(@Nullable Launcher launcher) {
            this.launcher = launcher;
            return this;
        }

        public Builder environment(@Nullable EnvVars environment) {
            this.environment = environment;
            return this;
        }

        public Builder computer(@Nullable Computer computer) {
            this.computer = computer;
            return this;
        }

        public Builder listener(@Nullable TaskListener listener) {
            this.listener = listener;
            return this;
        }

        public Builder authentication(@Nullable Authentication authentication) {
            this.authentication = authentication;
            return this;
        }

        public Builder masker(@Nullable SecretMasker masker) {
            this.masker = masker;
            return this;
        }

        public Builder conversationId(@Nullable UUID conversationId) {
            this.conversationId = conversationId;
            return this;
        }

        /** Sets a starting value in {@link ToolContext#attributes()}. */
        public Builder attribute(String key, Object value) {
            attributes.put(Objects.requireNonNull(key, "key"), Objects.requireNonNull(value, "value"));
            return this;
        }

        public ToolContext build() {
            return new ToolContext(this, null, new ConcurrentHashMap<>(attributes));
        }
    }
}
