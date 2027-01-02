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
     * itself, and both {@code /} and {@code \} separate segments. The path is then checked on the agent with
     * {@link FilePath#isDescendant(String)}, which resolves the real location of the part of the path that exists, so
     * that a symbolic link inside the workspace that points outside it (or a broken one) is refused too. The path does
     * not have to exist, so tools can resolve files they are about to create.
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
     * Runs on the agent: tells whether a normalized relative path stays inside the workspace once symbolic links are
     * followed. {@link FilePath#isDescendant(String)} does the check, on the deepest part of the path that exists: it
     * resolves real paths, so a link inside the workspace that points outside it is refused, and so is a broken link,
     * whose target could be created outside the workspace. The rest of the path does not exist yet, so it can't
     * contain links. A path of which nothing exists is inside.
     */
    private static final class IsInside extends MasterToSlaveFileCallable<Boolean> {
        @Serial
        private static final long serialVersionUID = 1L;

        private final String relativePath;

        IsInside(String relativePath) {
            this.relativePath = relativePath;
        }

        @Override
        public Boolean invoke(File workspace, VirtualChannel channel) throws IOException, InterruptedException {
            if (new File(relativePath).isAbsolute()) {
                return false;
            }
            String existing = deepestExistingPart(workspace.toPath(), relativePath);
            if (existing.isEmpty()) {
                return true;
            }
            return new FilePath(workspace).isDescendant(existing);
        }
    }

    /**
     * @param root The workspace
     * @param relativePath A normalized relative path, with {@code /} between segments
     * @return The longest leading part of the path that exists, counting a symbolic link as existing even when it is
     *     broken, or an empty string when not even its first segment exists
     */
    static String deepestExistingPart(Path root, String relativePath) {
        List<String> existing = new ArrayList<>();
        Path current = root;
        for (String segment : relativePath.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            current = current.resolve(segment);
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                break;
            }
            existing.add(segment);
        }
        return String.join("/", existing);
    }
}
