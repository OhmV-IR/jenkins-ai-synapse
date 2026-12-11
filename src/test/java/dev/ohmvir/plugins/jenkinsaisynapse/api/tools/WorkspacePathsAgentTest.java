package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import hudson.FilePath;
import hudson.Functions;
import hudson.slaves.DumbSlave;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Runs the path checks on an agent, where {@link WorkspacePaths#resolveInside} does its symlink check remotely. */
@WithJenkins
public class WorkspacePathsAgentTest {
    @Test
    public void checksRunOnTheAgent(JenkinsRule j) throws Exception {
        DumbSlave agent = j.createOnlineSlave();
        FilePath root = agent.getRootPath();
        FilePath workspace = root.child("workspace/job");
        workspace.mkdirs();
        assertTrue(workspace.getChannel() != null);

        assertEquals(workspace.child("src/a.txt"), WorkspacePaths.resolveInside(workspace, "src/a.txt"));
        assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, "../x"));
        assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, "/etc/passwd"));
        assertThrows(ToolException.class, () -> WorkspacePaths.resolveInside(workspace, "C:\\x"));

        assumeFalse(Functions.isWindows(), "creating symbolic links needs extra rights on Windows");
        FilePath outside = root.child("outside");
        outside.mkdirs();
        outside.child("secret.txt").write("secret", "UTF-8");
        workspace.child("link").symlinkTo(outside.getRemote(), j.createTaskListener());
        ToolException e = assertThrows(
                ToolException.class, () -> WorkspacePaths.resolveInside(workspace, "link/secret.txt"));
        assertTrue(e.getMessage().contains("symbolic link"), e.getMessage());
    }
}
