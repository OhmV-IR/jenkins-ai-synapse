package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import hudson.FilePath;
import hudson.Functions;
import hudson.Launcher;
import hudson.slaves.DumbSlave;
import hudson.util.ArgumentListBuilder;
import hudson.util.StreamTaskListener;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
public class ToolProcessTest {
    private JenkinsRule j;
    private ByteArrayOutputStream log;
    private StreamTaskListener listener;

    @BeforeEach
    public void setUp(JenkinsRule rule) throws Exception {
        assumeFalse(Functions.isWindows(), "these tests use /bin/sh");
        j = rule;
        log = new ByteArrayOutputStream();
        listener = new StreamTaskListener(log, StandardCharsets.UTF_8);
    }

    private String logText() {
        listener.getLogger().flush();
        return log.toString(StandardCharsets.UTF_8);
    }

    private static ArgumentListBuilder sh(String script) {
        return new ArgumentListBuilder("/bin/sh", "-c", script);
    }

    @Test
    public void runsASimpleCommandOnTheController() throws Exception {
        FilePath dir = new FilePath(j.jenkins.getRootDir()).child("tool-process");
        dir.mkdirs();
        ToolProcess.Result result = ToolProcess.on(j.createLocalLauncher(), dir, listener)
                .args(sh("echo hello; echo oops 1>&2; exit 3"))
                .run();
        assertEquals(3, result.exitCode());
        assertFalse(result.timedOut());
        assertTrue(result.output().contains("hello\n"), result.output());
        assertTrue(result.output().contains("oops\n"), result.output());
        assertEquals(2, result.lineCount());
        assertTrue(logText().contains("hello"), logText());
        String described = result.describe();
        assertTrue(described.startsWith("exit_code: 3\ntimed_out: false\n"), described);
        assertTrue(described.contains("--- output (stdout and stderr, 2 lines) ---\n"), described);
    }

    @Test
    public void runsOnAnAgentInTheGivenDirectoryWithTheEnvironment() throws Exception {
        DumbSlave agent = j.createOnlineSlave();
        FilePath workspace = agent.getRootPath().child("ws");
        workspace.child("sub").mkdirs();
        Launcher launcher = agent.createLauncher(listener);
        ToolContext context = ToolContext.builder()
                .workspace(workspace)
                .launcher(launcher)
                .computer(agent.toComputer())
                .listener(listener)
                .build()
                .forTool("demo");
        ToolProcess.Result result = ToolProcess.on(context)
                .args(sh("echo here > marker.txt; echo \"greeting=$GREETING\""))
                .dir(workspace.child("sub"))
                .env(Map.of("GREETING", "hi there"))
                .run();
        assertEquals(0, result.exitCode());
        assertTrue(workspace.child("sub/marker.txt").exists());
        assertTrue(result.output().contains("greeting=hi there"), result.output());
        assertTrue(logText().contains("[AI tool demo] greeting=hi there"), logText());
    }

    @Test
    public void killsTheProgramAfterTheTimeout() throws Exception {
        FilePath dir = new FilePath(j.jenkins.getRootDir());
        long start = System.nanoTime();
        ToolProcess.Result result = ToolProcess.on(j.createLocalLauncher(), dir, listener)
                .args(sh("sleep 600"))
                .timeout(Duration.ofSeconds(1))
                .run();
        assertTrue(result.timedOut());
        assertNotEquals(0, result.exitCode());
        // Left alone the program would run for 10 minutes; allow a busy agent plenty of time to stop it
        long seconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();
        assertTrue(seconds < 120, "stopping the program took " + seconds + " s");
    }

    @Test
    public void masksSecretsInTheOutputAndTheLog() throws Exception {
        FilePath dir = new FilePath(j.jenkins.getRootDir());
        ToolContext context = ToolContext.builder()
                .workspace(dir)
                .launcher(j.createLocalLauncher())
                .listener(listener)
                .build();
        context.masker().addSecret("s3cret-token");
        ToolProcess.Result result = ToolProcess.on(context)
                .args(sh("echo token=$TOKEN; echo other=mirror-pass"))
                .env(Map.of("TOKEN", "s3cret-token"))
                .masking(List.of("mirror-pass"))
                .run();
        assertTrue(result.output().contains("token=****"), result.output());
        assertTrue(result.output().contains("other=****"), result.output());
        assertFalse(result.output().contains("s3cret-token"));
        assertFalse(logText().contains("s3cret-token"), logText());
        assertFalse(logText().contains("mirror-pass"), logText());
    }

    @Test
    public void keepsTheFirstAndLastLines() throws Exception {
        FilePath dir = new FilePath(j.jenkins.getRootDir());
        ToolProcess.Result result = ToolProcess.on(j.createLocalLauncher(), dir, listener)
                .args(sh("i=1; while [ $i -le 1000 ]; do echo line$i; i=$((i+1)); done"))
                .output(3, 2, 0)
                .logOutput(false)
                .run();
        assertEquals(1000, result.lineCount());
        assertEquals(995, result.omittedLines());
        assertEquals("line1\nline2\nline3\n[... 995 lines omitted ...]\nline999\nline1000\n", result.output());
        assertFalse(logText().contains("line500"));
    }

    @Test
    public void needsAWorkspaceAndLauncherFromTheContext() {
        assertThrows(IllegalStateException.class, () -> ToolProcess.on(ToolContext.none()));
    }
}
