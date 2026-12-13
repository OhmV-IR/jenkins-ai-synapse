package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import hudson.FilePath;
import hudson.Functions;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class WorkspacePathsTest {
    @TempDir
    Path temp;

    private FilePath workspace() throws Exception {
        Path workspace = temp.resolve("ws");
        Files.createDirectories(workspace);
        return new FilePath(workspace.toFile());
    }

    @Test
    public void normalNestedPathsResolveInside() throws Exception {
        FilePath workspace = workspace();
        assertEquals(
                workspace.child("src/main/App.java"), WorkspacePaths.resolveInside(workspace, "src/main/App.java"));
        assertEquals(workspace.child("src/App.java"), WorkspacePaths.resolveInside(workspace, "./src/./App.java"));
        assertEquals(workspace.child("b"), WorkspacePaths.resolveInside(workspace, "a/../b"));
        assertEquals(workspace.child("a/b"), WorkspacePaths.resolveInside(workspace, "a\\b"));
        assertEquals(workspace, WorkspacePaths.resolveInside(workspace, "."));
        assertEquals(
                workspace.child("not/there/yet.txt"), WorkspacePaths.resolveInside(workspace, "not/there/yet.txt"));
    }

    @Test
    public void pathsLeavingTheWorkspaceAreRefused() throws Exception {
        FilePath workspace = workspace();
        for (String path : new String[] {"../x", "..", "a/../../x", "..\\x", "a\\..\\..\\x"}) {
            ToolException e = assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, path));
            assertTrue(e.getMessage().contains("outside the workspace"), e.getMessage());
        }
    }

    @Test
    public void absolutePathsAreRefused() throws Exception {
        FilePath workspace = workspace();
        for (String path : new String[] {"/etc/passwd", "C:\\x", "c:/x", "C:", "\\\\server\\share\\x", "\\x", "~/x"}) {
            ToolException e = assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, path));
            assertTrue(e.getMessage().contains("absolute"), path + ": " + e.getMessage());
        }
        String inside = workspace.getRemote() + "/file.txt";
        assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, inside));
    }

    @Test
    public void emptyPathsAreRefused() throws Exception {
        FilePath workspace = workspace();
        for (String path : new String[] {null, "", "   "}) {
            ToolException e = assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, path));
            assertTrue(e.getMessage().contains("empty"), e.getMessage());
        }
    }

    @Test
    public void symlinkPointingOutsideIsRefused() throws Exception {
        assumeFalse(Functions.isWindows(), "creating symbolic links needs extra rights on Windows");
        FilePath workspace = workspace();
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Files.createSymbolicLink(new File(workspace.getRemote(), "link").toPath(), outside);
        Files.createDirectories(new File(workspace.getRemote(), "real").toPath());
        Files.createSymbolicLink(
                new File(workspace.getRemote(), "inner").toPath(), new File(workspace.getRemote(), "real").toPath());

        ToolException e = assertThrows(
                ToolException.class, () -> WorkspacePaths.resolveInside(workspace, "link/secret.txt"));
        assertTrue(e.getMessage().contains("symbolic link"), e.getMessage());
        assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, "link"));
        assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, "link/new/file.txt"));
        // A link that stays inside the workspace is fine
        assertEquals(workspace.child("inner/x.txt"), WorkspacePaths.resolveInside(workspace, "inner/x.txt"));
    }

    @Test
    public void brokenSymlinkIsRefused() throws Exception {
        assumeFalse(Functions.isWindows(), "creating symbolic links needs extra rights on Windows");
        FilePath workspace = workspace();
        Files.createSymbolicLink(
                new File(workspace.getRemote(), "dangling").toPath(), temp.resolve("does-not-exist"));
        assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, "dangling"));
    }

    @Test
    public void aWorkspaceBehindASymlinkStillWorks() throws Exception {
        assumeFalse(Functions.isWindows(), "creating symbolic links needs extra rights on Windows");
        Path real = Files.createDirectories(temp.resolve("real-ws"));
        Path link = Files.createSymbolicLink(temp.resolve("ws-link"), real);
        FilePath workspace = new FilePath(link.toFile());
        assertEquals(workspace.child("a.txt"), WorkspacePaths.resolveInside(workspace, "a.txt"));
        Files.writeString(real.resolve("b.txt"), "b");
        assertEquals(workspace.child("b.txt"), WorkspacePaths.resolveInside(workspace, "b.txt"));
    }

    @Test
    public void onlyTheExistingPartOfAPathIsCheckedOnDisk() throws Exception {
        Path root = temp.resolve("parts");
        Files.createDirectories(root.resolve("a/b"));
        assertEquals("a/b", WorkspacePaths.deepestExistingPart(root, "a/b/c/d"));
        assertEquals("a", WorkspacePaths.deepestExistingPart(root, "a/x/b"));
        assertEquals("", WorkspacePaths.deepestExistingPart(root, "x/a"));
        assertEquals("", WorkspacePaths.deepestExistingPart(temp.resolve("no-such-workspace"), "a"));
    }
}
