package dev.ohmvir.plugins.jenkinsaisynapse.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.ohmvir.plugins.jenkinsaisynapse.configuration.prompts.SimplePrompt;
import java.util.List;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class SystemPageTest {
    @Test
    void systemPageRendersEverySection(JenkinsRule j) throws Exception {
        String page = j.createWebClient().goTo("manage/configure").asNormalizedText();
        assertTrue(page.contains("AI Requests"), "the AI Requests section is on the System page");
        assertTrue(page.contains("Usage Statistics"), "sections from Jenkins after it still render");
    }

    @Test
    void savingTheSystemPageKeepsSettingsEditedElsewhere(JenkinsRule j) throws Exception {
        PromptsConfiguration prompts = PromptsConfiguration.get();
        prompts.setPrompts(List.of(new SimplePrompt("greeting", "Say hello")));
        String before = Jenkins.XSTREAM2.toXML(prompts);
        j.configRoundtrip();
        assertEquals(before, Jenkins.XSTREAM2.toXML(prompts), "prompts unchanged by a System page save");
        assertEquals(1, prompts.getPrompts().size());
    }
}
