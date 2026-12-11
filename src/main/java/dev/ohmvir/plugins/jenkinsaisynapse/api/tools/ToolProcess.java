package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import hudson.EnvVars;
import hudson.FilePath;
import hudson.Launcher;
import hudson.Proc;
import hudson.model.Computer;
import hudson.model.TaskListener;
import hudson.util.ArgumentListBuilder;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.util.Timer;
import org.jspecify.annotations.Nullable;

/**
 * One way to run a program on the agent from a tool or an installer: a fixed argument list (no shell), a timeout,
 * kill on abort, and output that is masked, written to the build log and kept bounded to its first and last lines.
 *
 * <pre>{@code
 * ToolProcess.Result result = ToolProcess.on(ctx)
 *         .args(new ArgumentListBuilder("gitleaks", "detect", "--no-banner"))
 *         .dir(WorkspacePaths.resolveInside(ctx.requireWorkspace(), "src"))
 *         .timeout(Duration.ofMinutes(5))
 *         .output(50, 200, 0)
 *         .run();
 * return result.describe();
 * }</pre>
 *
 * A non-zero exit code is not an error: tools usually report it to the model, which needs to see it.
 */
public final class ToolProcess {
    private static final Logger LOGGER = Logger.getLogger(ToolProcess.class.getName());

    /** Lines kept from the start of the output unless {@link Builder#output} says otherwise. */
    public static final int DEFAULT_HEAD_LINES = 200;

    /** Lines kept from the end of the output unless {@link Builder#output} says otherwise. */
    public static final int DEFAULT_TAIL_LINES = 400;

    /** A line longer than this is split, so that output without line breaks can't fill the controller's memory. */
    static final int MAX_LINE_CHARS = 64 * 1024;

    private ToolProcess() {}

    /**
     * Runs in the calling build's workspace, on its agent, with its environment, logging to its build log and masking
     * the request's secrets.
     *
     * @throws IllegalStateException If the context has no workspace or launcher: call
     *     {@link ToolContext#requireWorkspace()} and {@link ToolContext#requireLauncher()} first, which give the model
     *     a useful error
     */
    public static Builder on(ToolContext ctx) {
        FilePath workspace = ctx.workspace();
        Launcher launcher = ctx.launcher();
        if (workspace == null || launcher == null) {
            throw new IllegalStateException("ToolProcess.on(ctx) needs a workspace and a launcher: call"
                    + " ctx.requireWorkspace() and ctx.requireLauncher() first");
        }
        Builder builder = new Builder(launcher, workspace, ctx.listener());
        builder.masker = ctx.masker();
        builder.logPrefix = ctx.toolName() == null ? "[AI tool] " : "[AI tool " + ctx.toolName() + "] ";
        EnvVars environment = ctx.environment();
        if (environment != null) {
            builder.baseEnvironment = new EnvVars(environment);
        }
        Computer computer = ctx.computer();
        if (computer != null) {
            Charset charset = computer.getDefaultCharset();
            if (charset != null) {
                builder.charset = charset;
            }
        }
        return builder;
    }

    /**
     * Runs without a {@link ToolContext}, for example from a {@code ToolInstaller}. Nothing is masked unless
     * {@link Builder#masking(Collection)} is given, and the program inherits the launcher's environment plus
     * {@link Builder#env(Map)}.
     *
     * @param launcher A launcher for the node to run on
     * @param dir The working directory, on that node
     * @param listener Where to log the command and its output
     */
    public static Builder on(Launcher launcher, FilePath dir, TaskListener listener) {
        return new Builder(
                Objects.requireNonNull(launcher, "launcher"),
                Objects.requireNonNull(dir, "dir"),
                listener == null ? TaskListener.NULL : listener);
    }

    /** Sets up and runs one program. Not thread safe; use one builder per run. */
    public static final class Builder {
        private final Launcher launcher;
        private final TaskListener listener;
        private FilePath dir;
        private @Nullable ArgumentListBuilder args;
        private @Nullable EnvVars baseEnvironment;
        private final Map<String, String> extraEnvironment = new LinkedHashMap<>();
        private Duration timeout = Duration.ZERO;
        private int headLines = DEFAULT_HEAD_LINES;
        private int tailLines = DEFAULT_TAIL_LINES;
        private int maxChars;
        private @Nullable SecretMasker masker;
        private final List<String> extraSecrets = new ArrayList<>();
        private boolean logOutput = true;
        private String logPrefix = "";
        private Charset charset = StandardCharsets.UTF_8;

        private Builder(Launcher launcher, FilePath dir, TaskListener listener) {
            this.launcher = launcher;
            this.dir = dir;
            this.listener = listener;
        }

        /** The program and its arguments. They are passed as they are, without a shell. */
        public Builder args(ArgumentListBuilder args) {
            this.args = Objects.requireNonNull(args, "args").clone();
            return this;
        }

        /** Same as {@link #args(ArgumentListBuilder)}. */
        public Builder args(String... args) {
            return args(new ArgumentListBuilder(args));
        }

        /** Environment variables to add or replace, on top of the build's environment when there is one. */
        public Builder env(Map<String, String> extra) {
            extraEnvironment.putAll(Objects.requireNonNull(extra, "extra"));
            return this;
        }

        /** The working directory, the workspace (or the directory given to {@code on}) by default. */
        public Builder dir(FilePath dir) {
            this.dir = Objects.requireNonNull(dir, "dir");
            return this;
        }

        /** Kills the program after this long. Zero (the default) means no timeout of its own. */
        public Builder timeout(Duration timeout) {
            if (timeout == null || timeout.isNegative()) {
                throw new IllegalArgumentException("timeout must not be negative");
            }
            this.timeout = timeout;
            return this;
        }

        /**
         * How much output to keep for {@link Result#output()}: the first headLines and last tailLines lines, at most
         * maxChars characters (0 for the global "Maximum tool output" setting). Defaults to 200, 400 and 0.
         */
        public Builder output(int headLines, int tailLines, int maxChars) {
            if (headLines < 0 || tailLines < 0 || maxChars < 0) {
                throw new IllegalArgumentException("output limits must not be negative");
            }
            if (headLines == 0 && tailLines == 0) {
                throw new IllegalArgumentException("output must keep at least one head or tail line");
            }
            this.headLines = headLines;
            this.tailLines = tailLines;
            this.maxChars = maxChars;
            return this;
        }

        /** Values to mask in the output and the log, in addition to the context's masker if there is one. */
        public Builder masking(Collection<String> secretValues) {
            for (String value : secretValues) {
                if (value != null && !value.isBlank()) {
                    extraSecrets.add(value);
                }
            }
            return this;
        }

        /** Whether to write the command and its output to the log, true by default. */
        public Builder logOutput(boolean logOutput) {
            this.logOutput = logOutput;
            return this;
        }

        /** The character set of the program's output, the agent's default by default (UTF-8 without a context). */
        public Builder charset(Charset charset) {
            this.charset = Objects.requireNonNull(charset, "charset");
            return this;
        }

        /**
         * Starts the program and waits for it to finish, killing it when the timeout passes or the thread is
         * interrupted (for example because the build was aborted).
         *
         * @return The exit code, whether it timed out, the bounded and masked output, and how long it ran
         * @throws IOException If the program can't be started
         * @throws InterruptedException If the thread was interrupted; the program has been killed
         */
        public Result run() throws IOException, InterruptedException {
            ArgumentListBuilder command = args;
            if (command == null || command.toList().isEmpty()) {
                throw new IllegalStateException("ToolProcess needs args(...) before run()");
            }
            UnaryOperator<String> mask = maskFunction();
            PrintStream log = listener.getLogger();
            if (logOutput) {
                log.println(mask.apply(logPrefix + "$ " + command));
            }
            EnvVars environment = baseEnvironment == null ? new EnvVars() : new EnvVars(baseEnvironment);
            environment.overrideAll(extraEnvironment);
            BoundedOutput output =
                    new BoundedOutput(headLines, tailLines, charset, mask, logOutput ? log : null, logPrefix);
            long start = System.nanoTime();
            Proc proc = launcher.launch()
                    .cmds(command)
                    .envs(environment)
                    .pwd(dir)
                    .stdout(output)
                    .quiet(true)
                    .start();
            AtomicBoolean timedOut = new AtomicBoolean();
            ScheduledFuture<?> killer = null;
            if (!timeout.isZero()) {
                killer = Timer.get()
                        .schedule(
                                () -> {
                                    timedOut.set(true);
                                    try {
                                        proc.kill();
                                    } catch (IOException | InterruptedException | RuntimeException e) {
                                        LOGGER.log(Level.WARNING, "Could not kill a timed out process", e);
                                    }
                                },
                                timeout.toMillis(),
                                TimeUnit.MILLISECONDS);
            }
            int exitCode;
            try {
                exitCode = proc.join();
            } catch (InterruptedException e) {
                kill(proc);
                throw e;
            } finally {
                if (killer != null) {
                    killer.cancel(false);
                }
                output.close();
            }
            Duration duration = Duration.ofNanos(System.nanoTime() - start);
            String text = ToolOutput.cutChars(
                    output.text(),
                    maxChars > 0 ? maxChars : ToolOutput.defaultMaxChars(),
                    headLines,
                    tailLines);
            if (timedOut.get() && logOutput) {
                log.println(logPrefix + "Killed after the timeout of " + timeout.toSeconds() + " seconds");
            }
            return new Result(exitCode, timedOut.get(), text, duration, output.lineCount(), output.omittedLines());
        }

        private UnaryOperator<String> maskFunction() {
            SecretMasker base = masker;
            SecretMasker extra = extraSecrets.isEmpty() ? null : SecretMasker.create(extraSecrets);
            return text -> {
                String masked = base == null ? text : base.mask(text);
                return extra == null ? masked : extra.mask(masked);
            };
        }

        private static void kill(Proc proc) {
            // A remote call fails while the thread is interrupted, so the flag is cleared for the kill and restored
            boolean interrupted = Thread.interrupted();
            try {
                proc.kill();
            } catch (IOException | InterruptedException | RuntimeException e) {
                LOGGER.log(Level.WARNING, "Could not kill an interrupted process", e);
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /**
     * The outcome of {@link Builder#run()}.
     *
     * @param exitCode The program's exit code. A killed program has the code the operating system gives it.
     * @param timedOut Whether the program was killed because the timeout passed
     * @param output Standard output and standard error together, masked and cut to the configured lines and characters
     * @param duration How long the program ran
     * @param lineCount How many lines the program wrote in all
     * @param omittedLines How many of them are left out of {@code output}
     */
    public record Result(
            int exitCode, boolean timedOut, String output, Duration duration, long lineCount, long omittedLines) {
        /**
         * @return A plain text summary for the model:
         *     <pre>
         * exit_code: 1
         * timed_out: false
         * duration_seconds: 42
         * --- output (stdout and stderr, 3,812 lines, showing first 200 and last 400) ---
         * ...
         * </pre>
         */
        public String describe() {
            StringBuilder out = new StringBuilder();
            out.append("exit_code: ").append(exitCode).append('\n');
            out.append("timed_out: ").append(timedOut).append('\n');
            out.append("duration_seconds: ").append(duration.toSeconds()).append('\n');
            out.append("--- output (stdout and stderr, ")
                    .append(String.format(Locale.ROOT, "%,d", lineCount))
                    .append(lineCount == 1 ? " line" : " lines");
            if (omittedLines > 0) {
                out.append(", ").append(String.format(Locale.ROOT, "%,d", omittedLines)).append(" left out");
            }
            out.append(") ---\n");
            out.append(output);
            return out.toString();
        }
    }

    /**
     * An output stream that splits the program's output into lines, masks each line, copies it to the build log, and
     * keeps only the first and last lines in memory.
     */
    static final class BoundedOutput extends OutputStream {
        private final int headLines;
        private final int tailLines;
        private final Charset charset;
        private final UnaryOperator<String> mask;
        private final @Nullable PrintStream log;
        private final String logPrefix;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();
        private final List<String> head = new ArrayList<>();
        private final Deque<String> tail = new ArrayDeque<>();
        private long lineCount;
        private boolean closed;

        BoundedOutput(
                int headLines,
                int tailLines,
                Charset charset,
                UnaryOperator<String> mask,
                @Nullable PrintStream log,
                String logPrefix) {
            this.headLines = headLines;
            this.tailLines = tailLines;
            this.charset = charset;
            this.mask = mask;
            this.log = log;
            this.logPrefix = logPrefix;
        }

        @Override
        public synchronized void write(int b) {
            if (b == '\n') {
                endLine();
                return;
            }
            line.write(b);
            if (line.size() >= MAX_LINE_CHARS) {
                endLine();
            }
        }

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            for (int i = offset; i < offset + length; i++) {
                write(bytes[i]);
            }
        }

        @Override
        public synchronized void close() {
            if (!closed && line.size() > 0) {
                endLine();
            }
            closed = true;
        }

        private void endLine() {
            String text = line.toString(charset);
            line.reset();
            if (text.endsWith("\r")) {
                text = text.substring(0, text.length() - 1);
            }
            text = mask.apply(text);
            lineCount++;
            if (log != null) {
                log.println(logPrefix + text);
            }
            if (head.size() < headLines) {
                head.add(text);
                return;
            }
            if (tailLines == 0) {
                return;
            }
            tail.addLast(text);
            if (tail.size() > tailLines) {
                tail.removeFirst();
            }
        }

        synchronized long lineCount() {
            return lineCount;
        }

        synchronized long omittedLines() {
            return lineCount - head.size() - tail.size();
        }

        /** @return The kept lines, with a note where lines were left out. */
        synchronized String text() {
            StringBuilder out = new StringBuilder();
            for (String text : head) {
                out.append(text).append('\n');
            }
            long omitted = omittedLines();
            if (omitted > 0) {
                out.append(ToolOutput.omittedLines(omitted)).append('\n');
            }
            for (String text : tail) {
                out.append(text).append('\n');
            }
            return out.toString();
        }
    }
}
