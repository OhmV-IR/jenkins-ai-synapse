# Jenkins AI Synapse

## Introduction

Provides a base API for interacting with AI models in Jenkins. Provides access to the core features of modern models including requests, thinking, tools and skills.

## Getting started

Install the plugin, at least one client implementation and likely a end workflow plugin, configure those in Jenkins and you're off!

The plugin requires Jenkins to run on Java 25 or newer.

### Using the API from another plugin

Releases are published to Maven Central:

```xml
<dependency>
  <groupId>dev.ohmvir.plugins</groupId>
  <artifactId>jenkinsaisynapse</artifactId>
  <version>VERSION</version>
</dependency>
```

Snapshot builds of `master` are published to `https://central.sonatype.com/repository/maven-snapshots/`.

## Skills

Skills don't need any support from the model provider. When a request with skills attached runs, the plugin lists each
skill's name and description in the system prompt and attaches the built-in `read_skill_file` tool, which the model
calls to load its `SKILL.md` and any files it references. Any model with the `TOOLS` and
`ADJUSTABLE_SYSTEM_PROMPT` capabilities can use skills.

## Security model for tools

Tools called by a model run with the authentication of the build that made the request. Without the
[Authorize Project](https://plugins.jenkins.io/authorize-project/) plugin (or another `QueueItemAuthenticator`) that is
`SYSTEM`, which has full administrator rights. The model decides which tools to call, and its choices can be influenced
by untrusted content in the prompt, such as pull request diffs, issue text or build logs. A prompt injection can
therefore make a tool do anything it can do as `SYSTEM`.

- Configure Authorize Project so that builds that use tools run as a limited user. The build log shows a warning when a
  request with tools runs as `SYSTEM`, and logs each tool call with the user it ran as.
- Only attach the tools a request needs.
- Tool authors should treat all arguments as untrusted input and check permissions explicitly with
  `Jenkins.get().checkPermission(...)`. Those checks pass under `SYSTEM`. See the `Tool` Javadoc.
- Tools that change things outside the build (run commands, push, post, trigger or delete) say so with
  `Tool.isSensitive()`. In a build that runs as `SYSTEM` they are refused, and the model is told why, unless an
  administrator ticks *Allow sensitive tools in builds that run as SYSTEM* under *Manage Jenkins > System > AI
  Requests*. That setting is off by default.
- Other plugins can add a `ToolCallGate` extension, which is asked before every tool call and can allow it, deny it
  with a reason for the model, or wait for a person to decide. A gate runs in the request, so a model that was talked
  into misusing a tool can't skip it.
- Secret values that a tool binds are masked (`****`) in what goes back to the model, in the build log and in the
  recorded conversation, together with the build's own credentials. Tool output is capped at *Maximum tool output*
  characters (50,000 by default), keeping its first and last lines.

## Tools that use the build

A tool method may take a `ToolContext` as its first parameter, before its arguments. It then sees the calling build:
its run, workspace and launcher, environment, node, build log and authentication. Outside a `node` block there is no
workspace, launcher or node, and those parts are `null`; `requireWorkspace()`, `requireLauncher()` and `requireRun()`
return them or fail with a message that tells the model what went wrong. Tools without a `ToolContext` parameter keep
working unchanged.

```java
@Extension
public class CountLinesTool extends Tool {
    public CountLinesTool() throws NoSuchMethodException {}

    @Override public String getName() { return "count_lines"; }
    @Override public String getDescription() { return "Counts the lines of a file in the workspace"; }
    @Override public List<ToolArgumentDescription> getArguments() {
        return List.of(new ToolArgumentDescription("path", String.class, "File relative to the workspace", true));
    }

    public String count_lines(ToolContext ctx, String path) throws ToolException, IOException, InterruptedException {
        FilePath file = WorkspacePaths.resolveInside(ctx.requireWorkspace(), path);
        if (!file.exists()) {
            throw new ToolException("There is no file " + path + " in the workspace");
        }
        ctx.log("counting the lines of " + path);    // "[AI tool count_lines] ..." in the build log, masked
        return String.valueOf(file.readToString().lines().count());
    }
}
```

The core plugin has the pieces such tools share, in `dev.ohmvir.plugins.jenkinsaisynapse.api.tools`:

- `ToolException`: throw it to fail with a sentence for the model; only its message is sent back.
- `WorkspacePaths.resolveInside(workspace, path)`: resolves a path the model gave inside the workspace. Absolute
  paths, `..` that leaves the workspace and symbolic links that point outside it are refused, checked on the agent.
- `BuildLookup.resolveJob(ctx, job)` and `BuildLookup.resolveRun(ctx, job, build)`: find a job by full name and a build
  by number or permalink (`last`, `lastFailed`, `lastSuccessful`, ...), with the build's permissions. Empty names mean
  the calling build. A job the build can't see gets the same answer as one that doesn't exist.
- `ctx.masker().addSecret(value)`: call it for every credential value a tool binds, before using it.
- `ToolOutput.truncate(text, maxChars, headLines, tailLines)` keeps the start and end of long output, and
  `ToolOutput.untrusted(source, text)` wraps text from outside (pull request bodies, logs, issue text) so that the model
  treats it as data.
- `ToolProcess.on(ctx)` runs a program on the build's agent: a fixed argument list without a shell, a timeout, kill on
  abort, masked output in the build log, and a bounded result. `ToolProcess.on(launcher, dir, listener)` does the same
  without a build, for example in a tool installer.
- `Tool.isSensitive()` and `ToolCallGate`, see the security model above.

Code that runs on an agent goes through a `MasterToSlaveFileCallable` or `MasterToSlaveCallable`, never a plain
`Callable`. A `ToolContext` is only valid during the call: don't keep it in a field.

### Testing tool plugins

The core plugin publishes a `tests` jar with `ScriptedModelProvider`, a fake model that answers with scripted tool
calls and then text, and records the tool results it got. Tests then run a real Pipeline through the real request path
(permissions, gates and masking) without a real model:

```xml
<dependency>
  <groupId>dev.ohmvir.plugins</groupId>
  <artifactId>jenkinsaisynapse</artifactId>
  <version>VERSION</version>
  <classifier>tests</classifier>
  <scope>test</scope>
</dependency>
```

```java
ScriptedModelProvider model = ScriptedModelProvider.install(j, "scripted:test",
        step(toolCall("count_lines", Map.of("path", "README.md"))),
        step(text("done")));
// run a Pipeline with aiRequest(prompt: '...', model: 'scripted:test', tools: ['count_lines']) inside node { }
assertTrue(model.getToolResult("count_lines").isSuccessful());
```

## Using models in jobs

### Pipeline

The `aiRequest` step sends a request to a model, runs any tools the model calls, and returns the answer. Progress
is written to the build log as it happens, and aborting the build cancels the request.

```groovy
def summary = aiRequest 'Summarize the changes in this build'

def review = aiRequest(
    promptId: 'code-review',
    prompt: diff,
    model: 'anthropic:claude-opus-5-5',
    skills: ['java-style'],
    returnDetails: true)
echo review.text
echo "Used ${review.usage?.outputTokens} output tokens"
```

`tools: [...]` lists the names of tools to make available, such as those provided by other plugins; `skills` also
attaches the built-in `read_skill_file` tool. An unknown tool name fails the request.

With `returnDetails: true` the step returns a map with `text`, `thinking`, `toolCalls`, `citations`, `files`,
`finishReason`, `usage`, `model` and `conversationId`. Other options are `systemPrompt`, `temperature`,
`maxOutputTokens`, `thinkingLevel`, `topP`, `topK`, `stopSequences`, `timeout`, `expandEnvVars` and `quiet`.

Inside a `node` block the step can also attach workspace files and save what the model produces:

```groovy
node {
    def result = aiRequest(
        prompt: 'Draw a diagram of this design',
        files: ['design.md'],                 // images, audio and video are sent as such, anything else as a file
        outputTypes: ['text', 'image'],       // only models that can produce all of these are used
        outputDir: 'ai-output',               // images, audio, video and files the model produces are saved here
        returnDetails: true)
    echo "Saved ${result.files*.path}"
}
```

### Freestyle

Add the *Send a request to an AI model* build step. All of its fields accept build variables such as `${GIT_COMMIT}`.

Each request made by a build is recorded on that build under *AI Conversations*, and is deleted with the build.

## Configuration as code

Models, base prompts and skills can be managed with the
[Configuration as Code](https://plugins.jenkins.io/configuration-as-code/) plugin:

```yaml
unclassified:
  aiModels:
    models:
      - anthropic:
          modelName: "claude-opus-5-5"
          modelDisplayName: "Claude Opus"
  aiPrompts:
    prompts:
      - simplePrompt:
          promptId: "summarize"
          promptText: "Summarize the build"
  aiSkills:
    skills:
      - basicSkill:
          skillName: "reviewer"
          skillDescription: "Reviews code"
          skillText: "Review the code carefully"
```

Settings from earlier versions (`models.xml`, `prompts.xml` and `skills.xml` in `JENKINS_HOME`) are migrated
automatically on startup; the old files are kept with a `.migrated` suffix.

## Writing a provider

A provider plugin implements one extension point, `ModelProvider`, for its own `ModelConfiguration` subclass:

```java
@Extension
public class MyProvider extends ModelProvider<MyModelConfiguration> {
    public MyProvider() {
        super(MyModelConfiguration.class);
    }

    @Override
    protected ModelData describe(MyModelConfiguration config) {
        ModelData data = new ModelData(config);
        data.getCapabilities().add(ModelCapability.TOOLS);
        data.getCapabilities().add(ModelCapability.of("myvendor:computer-use"));
        data.getInputs().add(ModelInputType.TEXT);
        data.getOutputs().add(ModelOutputType.UNSTRUCTURED_TEXT);
        return data;
    }

    @Override
    protected ModelClient createClient(MyModelConfiguration config) {
        return (modelData, request, turnInputs) -> callMyApi(config, request, turnInputs);
    }
}
```

Capabilities, input types and output types the core plugin doesn't define can be added with a namespaced id such as
`ModelCapability.of("myvendor:computer-use")` or `ModelInputType.of("myvendor:pdf")`.

## Choosing a model

A request runs on the model named with `ModelRequest.setModelId(...)` (or the `model` option of the `aiRequest` and
freestyle build steps). If no model is named, it runs on the first model that can handle it, in the order the models
are listed on the Models page. A requested thinking level is mapped to the nearest level the model supports.

## Contributing

Refer to our [contribution guidelines](https://github.com/jenkinsci/.github/blob/master/CONTRIBUTING.md)

## LICENSE

Licensed under the [GNU Lesser General Public License v3.0](COPYING.LESSER), which supplements the
[GNU General Public License v3.0](COPYING).
