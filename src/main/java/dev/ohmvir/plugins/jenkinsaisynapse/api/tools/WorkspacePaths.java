package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import hudson.FilePath;
import hudson.remoting.VirtualChannel;
import java.io.File;
import java.io.IOException;
import java.io.Serial;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;
import jenkins.MasterToSlaveFileCallable;
import org.jspecify.annotations.Nullable;

/**
 * Resolves paths a model gives relative to a workspace, so that they can't leave it. Every tool that takes a path
 * from the model must go through {@link #resolveInside(FilePath, String)}.
 */
public final class WorkspacePaths {
    /** A Windows drive such as {@code C:}, {@code C:\x} or {@code C:/x}, at the start of a path. */
    private static final Pattern WINDOWS_DRIVE = Pattern.compile("^[A-Za-z]:.*", Pattern.DOTALL);

    private WorkspacePaths() {}

    /**
     * Resolves a model-supplied relative path inside the workspace, following symlinks, or throws ToolException.
     *
     * <p>Absolute paths ({@code /etc/passwd}, {@code C:\x}, {@code \\server\share}), empty paths and {@code ..}
     * segments that leave the workspace are refused before anything is sent to the agent. {@code .} is the workspace
     * itself, and both {@code /} and {@code \} separate segments. The path is then checked on the agent, where the
     * existing part of it is resolved to its real location, so that a symbolic link inside the workspace that points
     * outside it is refused too. The path does not have to exist.
     *
     * @param workspace The workspace, usually {@link ToolContext#requireWorkspace()}
     * @param relativePath The path the model gave
     * @return The resolved path, normalized, on the workspace's channel
     * @throws ToolException With a message for the model if the path is not inside the workspace
     */
    public static FilePath resolveInside(FilePath workspace, @Nullable String relativePath)
            throws ToolException, IOException, InterruptedException {
        String normalized = normalize(relativePath);
        if (normalized.isEmpty()) {
            return workspace;
        }
        if (!workspace.act(new IsInside(normalized))) {
            throw new ToolException("The path '" + relativePath + "' leads outside the workspace through a symbolic"
                    + " link. Use a path inside the workspace.");
        }
        return workspace.child(normalized);
    }

    /**
     * Checks a path without looking at the file system: refuses empty and absolute paths and {@code ..} segments that
     * leave the workspace.
     *
     * @return The path with {@code .} and {@code ..} segments resolved and {@code /} between segments, empty for the
     *     workspace itself
     * @throws ToolException With a message for the model if the path is not a relative path inside the workspace
     */
    static String normalize(@Nullable String relativePath) throws ToolException {
        if (relativePath == null || relativePath.isBlank()) {
            throw new ToolException(
                    "The path is empty. Give a path relative to the workspace, or '.' for the workspace itself.");
        }
        if (relativePath.indexOf('\0') >= 0) {
            throw new ToolException("The path contains a NUL character.");
        }
        String path = relativePath.strip();
        if (path.startsWith("/")
                || path.startsWith("\\")
                || path.equals("~")
                || path.startsWith("~/")
                || path.startsWith("~\\")
                || WINDOWS_DRIVE.matcher(path).matches()) {
            throw new ToolException("The path '" + relativePath + "' is absolute. Give a path relative to the"
                    + " workspace, such as src/main.c.");
        }
        Deque<String> segments = new ArrayDeque<>();
        for (String segment : path.split("[/\\\\]+")) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..")) {
                if (segments.isEmpty()) {
                    throw new ToolException("The path '" + relativePath + "' leads outside the workspace. Give a"
                            + " path inside the workspace.");
                }
                segments.removeLast();
                continue;
            }
            segments.addLast(segment);
        }
        return String.join("/", segments);
    }

    /**
     * Runs on the agent: tells whether the real location of a normalized relative path is inside the real location
     * of the workspace. The part of the path that exists is resolved with {@link Path#toRealPath}, which follows
     * every symbolic link in it; the rest cannot contain links because it does not exist.
     */
    private static final class IsInside extends MasterToSlaveFileCallable<Boolean> {
        @Serial
        private static final long serialVersionUID = 1L;

        private final String relativePath;

        IsInside(String relativePath) {
            this.relativePath = relativePath;
        }

        @Override
        public Boolean invoke(File workspace, VirtualChannel channel) throws IOException {
            if (new File(relativePath).isAbsolute()) {
                return false;
            }
            Path root = workspace.toPath().toAbsolutePath().normalize();
            Path realRoot = realLocation(root);
            Path realTarget = realLocation(root.resolve(relativePath).normalize());
            return realRoot != null && realTarget != null && realTarget.startsWith(realRoot);
        }
    }

    /**
     * @return The real location of a path whose ending may not exist: the deepest existing ancestor (a link counts as
     *     existing even if it is broken) resolved with {@link Path#toRealPath}, followed by the rest. Null if that
     *     ancestor can't be resolved, for example a broken link, whose target could be created outside the workspace.
     */
    static @Nullable Path realLocation(Path path) {
        Path existing = path;
        List<Path> missing = new ArrayList<>();
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            Path name = existing.getFileName();
            if (name != null) {
                missing.add(0, name);
            }
            existing = existing.getParent();
        }
        if (existing == null) {
            return path;
        }
        Path real;
        try {
            real = existing.toRealPath();
        } catch (IOException e) {
            return null;
        }
        for (Path name : missing) {
            real = real.resolve(name.toString());
        }
        return real;
    }
}
