package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.ohmvir.plugins.jenkinsaisynapse.api.input.ToolCallResponseContent;
import dev.ohmvir.plugins.jenkinsaisynapse.api.output.ToolCallContent;
import hudson.Extension;
import hudson.ExtensionPoint;
import hudson.model.Describable;
import hudson.model.Descriptor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

/**
 * Annotate your tool class with {@link Extension} so it is registered with Jenkins.
 * Create a method in your class with the tool arguments that returns a String or void.
 * Supported argument types are String, int, long, double, float, boolean and their boxed equivalents.
 * Optional arguments the model omits are passed as null (or the primitive default value).
 * Must have a public no-arg constructor, no arguments should be taken in the tool class.
 * getName() should then match this method name
 * and getArguments() should match your arguments (in order).
 *
 * <h2>Tools that use the build</h2>
 * A tool method may take a {@link ToolContext} as its <em>first</em> parameter, before the arguments listed by
 * {@link #getArguments()}. It then receives the calling build's run, workspace, launcher, environment, node and log,
 * with {@code null} for the parts that don't exist (for example no workspace outside a {@code node} block):
 * <pre>{@code
 * @Extension
 * public class CountLinesTool extends Tool {
 *     public CountLinesTool() throws NoSuchMethodException {}
 *
 *     public String getName() { return "count_lines"; }
 *     public String getDescription() { return "Counts the lines of a workspace file"; }
 *     public List<ToolArgumentDescription> getArguments() {
 *         return List.of(new ToolArgumentDescription("path", String.class, "File relative to the workspace", true));
 *     }
 *
 *     public String count_lines(ToolContext ctx, String path)
 *             throws ToolException, IOException, InterruptedException {
 *         FilePath file = WorkspacePaths.resolveInside(ctx.requireWorkspace(), path);
 *         if (!file.exists()) {
 *             throw new ToolException("No file " + path + " in the workspace");
 *         }
 *         ctx.log("counting lines of " + path);
 *         return String.valueOf(file.readToString().lines().count());
 *     }
 * }
 * }</pre>
 * Throw {@link ToolException} to fail with a message the model can act on: only its message is sent back. Tools
 * without a {@code ToolContext} parameter keep working unchanged.
 *
 * <p>Any code that runs on an agent must go through a {@link jenkins.MasterToSlaveFileCallable} or
 * {@link jenkins.security.MasterToSlaveCallable}, never a plain {@code Callable}. Resolve every path the model gives
 * with {@link WorkspacePaths#resolveInside}, bound output with {@link ToolOutput#truncate}, wrap text from outside
 * sources with {@link ToolOutput#untrusted}, add every credential value to {@link ToolContext#masker()}, and run
 * programs with {@link ToolProcess}.
 *
 * <h2>Security model</h2>
 * A tool runs with the authentication of the build that made the request, and the model decides when to call it.
 * That authentication is {@link hudson.security.ACL#SYSTEM2} (full administrator rights) unless the Authorize Project
 * plugin or another {@code QueueItemAuthenticator} is configured, so a tool must not assume that its caller is trusted
 * or even a person. The model's choices, including the arguments it passes, can be influenced by untrusted content in
 * the prompt such as pull request diffs, issue text or build logs (prompt injection). Treat every argument as untrusted
 * input, do the least that the tool is for, and check permissions explicitly, for example with
 * {@code Jenkins.get().checkPermission(...)} or {@code item.checkPermission(...)}, instead of relying on the
 * caller being limited. Under {@code SYSTEM2} those checks pass, so a tool that changes things outside the build must
 * return {@code true} from {@link #isSensitive()}: such tools are refused in builds that run as SYSTEM unless an
 * administrator allows it. Every {@link ToolCallGate} is consulted before each call.
 */
public abstract class Tool implements Describable<Tool>, ExtensionPoint {
    private final Method toolMethod;
    private final boolean takesContext;
    private final Logger logger;

    /**
     * Finds the tool method: first one named {@link #getName()} with a leading {@link ToolContext} parameter followed
     * by the argument types, then one with only the argument types.
     *
     * @throws NoSuchMethodException If the class has neither
     */
    public Tool() throws NoSuchMethodException {
        logger = Logger.getLogger(getClass().getName());
        Class<?>[] argTypes =
                getArguments().stream().map(ToolArgumentDescription::getType).toArray(Class<?>[]::new);
        Class<?>[] withContextTypes = new Class<?>[argTypes.length + 1];
        withContextTypes[0] = ToolContext.class;
        System.arraycopy(argTypes, 0, withContextTypes, 1, argTypes.length);
        Method withContext = findMethod(getName(), withContextTypes);
        toolMethod = withContext != null ? withContext : getClass().getMethod(getName(), argTypes);
        takesContext = withContext != null;
    }

    private @Nullable Method findMethod(String name, Class<?>[] parameterTypes) {
        try {
            return getClass().getMethod(name, parameterTypes);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /**
     * @return Whether the tool method takes a {@link ToolContext} as its first parameter
     */
    public final boolean takesContext() {
        return takesContext;
    }

    /**
     * Tools that change things outside the build (push, post, trigger, delete, run commands) return true. They are
     * refused in builds that run as SYSTEM unless an administrator allows it, and approval gates can single them out.
     *
     * @return Whether the tool is sensitive, false by default
     */
    public boolean isSensitive() {
        return false;
    }

    /**
     * If the value returned by this function doesn't match a function on the class, the tool will fail to instantiate.
     * @return The name of the tool. Must also be the name of a method on the class with the arguments for the tool.
     */
    public abstract String getName();

    /**
     * @return The description of the tool. Should state what it does, and be concise.
     */
    public abstract String getDescription();

    /**
     * @return A list of the arguments to the tool function, their names, types and descriptions.
     */
    public abstract List<ToolArgumentDescription> getArguments();

    /**
     * Same as {@link #callTool(ToolCallContent, ToolContext)} with {@link ToolContext#none()}, for callers that have
     * no build.
     */
    public ToolCallResponseContent callTool(ToolCallContent toolCall) {
        return callTool(toolCall, ToolContext.none());
    }

    /**
     * Validates the model supplied arguments against {@link #getArguments()} and invokes the tool method, passing the
     * context first when the method takes one.
     * Never throws: any failure (missing or mistyped argument, exception in the tool) is returned as an unsuccessful
     * response so that it can be reported back to the model. A {@link ToolException} is returned with only its
     * message.
     * @param toolCall The model's call to this tool
     * @param context The calling build, see {@link ToolContext}
     * @return The tool output, or an unsuccessful response describing why the call failed
     */
    public ToolCallResponseContent callTool(ToolCallContent toolCall, ToolContext context) {
        String toolUseId = toolCall.getToolUseId();
        JsonNode toolCallParameters = toolCall.getToolArguments();
        if (toolCallParameters == null || toolCallParameters.isNull() || toolCallParameters.isMissingNode()) {
            toolCallParameters = JsonNodeFactory.instance.objectNode();
        }
        if (!toolCallParameters.isObject()) {
            return ToolCallResponseContent.error(toolUseId, this, "Tool arguments must be a JSON object.");
        }
        List<ToolArgumentDescription> arguments = getArguments();
        Set<String> knownNames =
                arguments.stream().map(ToolArgumentDescription::getName).collect(Collectors.toSet());
        Iterator<String> suppliedNames = toolCallParameters.fieldNames();
        while (suppliedNames.hasNext()) {
            String suppliedName = suppliedNames.next();
            if (!knownNames.contains(suppliedName)) {
                return ToolCallResponseContent.error(
                        toolUseId, this, "Unknown argument '" + suppliedName + "' for tool " + getName() + ".");
            }
        }

        int offset = takesContext ? 1 : 0;
        Object[] values = new Object[arguments.size() + offset];
        if (takesContext) {
            values[0] = (context == null ? ToolContext.none() : context).forTool(getName());
        }
        for (int i = 0; i < arguments.size(); i++) {
            ToolArgumentDescription argument = arguments.get(i);
            JsonNode jsonArg = toolCallParameters.get(argument.getName());
            if (jsonArg == null || jsonArg.isNull()) {
                if (argument.isRequired()) {
                    return ToolCallResponseContent.error(
                            toolUseId, this, "Missing required argument '" + argument.getName() + "'.");
                }
                values[i + offset] = defaultValue(argument.getType());
                continue;
            }
            Optional<Object> value = convertArgument(jsonArg, argument.getType());
            if (value.isEmpty()) {
                return ToolCallResponseContent.error(
                        toolUseId,
                        this,
                        "Argument '" + argument.getName() + "' must be of type "
                                + argument.getType().getSimpleName() + ".");
            }
            values[i + offset] = value.get();
        }

        Object returnValue;
        try {
            returnValue = toolMethod.invoke(this, values);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof ToolException toolException) {
                String message = toolException.getMessage();
                return ToolCallResponseContent.error(
                        toolUseId, this, message == null ? "Tool " + getName() + " failed." : message);
            }
            if (cause instanceof InterruptedException) {
                // Keep the interruption, so that the request stops instead of calling the model again
                Thread.currentThread().interrupt();
                return ToolCallResponseContent.error(toolUseId, this, "Tool " + getName() + " was interrupted.");
            }
            logger.log(Level.WARNING, "Tool " + getName() + " threw an exception", cause);
            return ToolCallResponseContent.error(
                    toolUseId,
                    this,
                    "Tool " + getName() + " failed: " + cause.getClass().getSimpleName()
                            + (cause.getMessage() == null ? "" : ": " + cause.getMessage()));
        } catch (Exception e) {
            logger.log(Level.SEVERE, "Failed to invoke tool " + getName(), e);
            return ToolCallResponseContent.error(toolUseId, this, "Tool " + getName() + " could not be invoked.");
        }
        if (returnValue == null) {
            return ToolCallResponseContent.success(toolUseId, this, "");
        }
        if (returnValue instanceof String returnValueStr) {
            return ToolCallResponseContent.success(toolUseId, this, returnValueStr);
        }
        logger.severe("Tool " + getName() + " returned unsupported type "
                + returnValue.getClass().getName() + ", only String is supported.");
        return ToolCallResponseContent.error(
                toolUseId, this, "Tool " + getName() + " returned an unsupported result type.");
    }

    private static @Nullable Object defaultValue(Class<?> type) {
        if (type.equals(int.class)) {
            return 0;
        } else if (type.equals(long.class)) {
            return 0L;
        } else if (type.equals(double.class)) {
            return 0d;
        } else if (type.equals(float.class)) {
            return 0f;
        } else if (type.equals(boolean.class)) {
            return false;
        }
        return null;
    }

    private Optional<Object> convertArgument(JsonNode jsonArg, Class<?> type) {
        if (type.equals(String.class)) {
            return jsonArg.isTextual() ? Optional.of(jsonArg.textValue()) : Optional.empty();
        } else if (type.equals(int.class) || type.equals(Integer.class)) {
            return jsonArg.isIntegralNumber() && jsonArg.canConvertToInt()
                    ? Optional.of(jsonArg.intValue())
                    : Optional.empty();
        } else if (type.equals(long.class) || type.equals(Long.class)) {
            return jsonArg.isIntegralNumber() && jsonArg.canConvertToLong()
                    ? Optional.of(jsonArg.longValue())
                    : Optional.empty();
        } else if (type.equals(double.class) || type.equals(Double.class)) {
            return jsonArg.isNumber() ? Optional.of(jsonArg.doubleValue()) : Optional.empty();
        } else if (type.equals(float.class) || type.equals(Float.class)) {
            return jsonArg.isNumber() ? Optional.of(jsonArg.floatValue()) : Optional.empty();
        } else if (type.equals(boolean.class) || type.equals(Boolean.class)) {
            return jsonArg.isBoolean() ? Optional.of(jsonArg.booleanValue()) : Optional.empty();
        }
        logger.severe("Tool " + getClass().getName() + " had an argument of type " + type.getName()
                + " which was not supported. Please use one of the supported types.");
        return Optional.empty();
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<Tool> {
        @Override
        public @NonNull String getDisplayName() {
            return "Tool";
        }
    }
}
