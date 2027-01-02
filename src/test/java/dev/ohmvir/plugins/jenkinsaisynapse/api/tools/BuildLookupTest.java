package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.Result;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FailureBuilder;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
public class BuildLookupTest {
    private JenkinsRule j;
    private FreeStyleProject app;
    private FreeStyleBuild first;
    private FreeStyleBuild second;

    @BeforeEach
    public void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        app = j.createFreeStyleProject("app");
        first = j.buildAndAssertSuccess(app);
        app.getBuildersList().add(new FailureBuilder());
        second = j.buildAndAssertStatus(Result.FAILURE, app);
    }

    private static ToolContext calledFrom(FreeStyleBuild build) {
        return ToolContext.builder().run(build).build();
    }

    @Test
    public void emptyJobIsTheCallingBuildsJob() throws Exception {
        assertSame(app, BuildLookup.resolveJob(calledFrom(first), ""));
        assertSame(app, BuildLookup.resolveJob(calledFrom(first), null));
        ToolException e = assertThrows(ToolException.class, () -> BuildLookup.resolveJob(ToolContext.none(), " "));
        assertTrue(e.getMessage().startsWith("No build"), e.getMessage());
    }

    @Test
    public void jobsAreFoundByFullName() throws Exception {
        assertSame(app, BuildLookup.resolveJob(ToolContext.none(), "app"));
        assertSame(app, BuildLookup.resolveJob(ToolContext.none(), "/app/"));
        ToolException e =
                assertThrows(ToolException.class, () -> BuildLookup.resolveJob(ToolContext.none(), "missing"));
        assertTrue(e.getMessage().contains("no job named 'missing'"), e.getMessage());
    }

    @Test
    public void hiddenJobsLookTheSameAsMissingOnes() throws Exception {
        FreeStyleProject secret = j.createFreeStyleProject("secret");
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ)
                .everywhere()
                .to("alice")
                .grant(Item.READ)
                .onItems(app)
                .to("alice"));
        try (ACLContext ignored = ACL.as2(User.getById("alice", true).impersonate2())) {
            assertSame(app, BuildLookup.resolveJob(ToolContext.none(), "app"));
            ToolException hidden =
                    assertThrows(ToolException.class, () -> BuildLookup.resolveJob(ToolContext.none(), "secret"));
            ToolException missing =
                    assertThrows(ToolException.class, () -> BuildLookup.resolveJob(ToolContext.none(), "nothing"));
            assertEquals(
                    missing.getMessage().replace("nothing", "secret"), hidden.getMessage(), "same answer as missing");
        }
        assertSame(secret, BuildLookup.resolveJob(ToolContext.none(), "secret"));
    }

    @Test
    public void buildsAreFoundByNumberOrPermalink() throws Exception {
        ToolContext none = ToolContext.none();
        assertSame(first, BuildLookup.resolveRun(none, "app", "1"));
        assertSame(first, BuildLookup.resolveRun(none, "app", "#1"));
        assertSame(second, BuildLookup.resolveRun(none, "app", "last"));
        assertSame(second, BuildLookup.resolveRun(none, "app", "lastBuild"));
        assertSame(first, BuildLookup.resolveRun(none, "app", "lastSuccessful"));
        assertSame(first, BuildLookup.resolveRun(none, "app", "lastSuccessfulBuild"));
        assertSame(second, BuildLookup.resolveRun(none, "app", "lastFailed"));
        assertSame(second, BuildLookup.resolveRun(none, "app", "LASTCOMPLETED"));
    }

    @Test
    public void emptyBuildIsTheCallingBuildOrTheLastOne() throws Exception {
        assertSame(first, BuildLookup.resolveRun(calledFrom(first), "", ""));
        assertSame(first, BuildLookup.resolveRun(calledFrom(first), "app", null));
        FreeStyleProject other = j.createFreeStyleProject("other");
        FreeStyleBuild otherBuild = j.buildAndAssertSuccess(other);
        assertSame(otherBuild, BuildLookup.resolveRun(calledFrom(first), "other", ""));
    }

    @Test
    public void unknownBuildsAreFriendlyErrors() {
        ToolContext none = ToolContext.none();
        ToolException missing = assertThrows(ToolException.class, () -> BuildLookup.resolveRun(none, "app", "99"));
        assertTrue(missing.getMessage().contains("has no build '99'"), missing.getMessage());
        ToolException nonsense =
                assertThrows(ToolException.class, () -> BuildLookup.resolveRun(none, "app", "yesterday"));
        assertTrue(nonsense.getMessage().contains("is not a build"), nonsense.getMessage());
        ToolException huge =
                assertThrows(ToolException.class, () -> BuildLookup.resolveRun(none, "app", "99999999999"));
        assertTrue(huge.getMessage().contains("too large"), huge.getMessage());
    }
}
