package dev.ohmvir.plugins.jenkinsaisynapse.api.tools;

import hudson.model.Job;
import hudson.model.Run;
import java.util.Locale;
import jenkins.model.Jenkins;
import org.jspecify.annotations.Nullable;
import org.springframework.security.access.AccessDeniedException;

/**
 * Finds the job and build a model names. Lookups go through Jenkins' own permission checks with the authentication
 * the tool runs as (the build's), so a model can never find a job its build couldn't see. A job that is hidden gets
 * the same answer as one that doesn't exist, so that tools don't reveal that hidden jobs exist.
 */
public final class BuildLookup {
    private BuildLookup() {}

    /**
     * @param ctx The calling build
     * @param job The full name of a job, such as {@code folder/my-job}, or empty for the calling build's job
     * @return The job
     * @throws ToolException If there is no such job that the build can see, or no calling build for an empty name
     */
    public static Job<?, ?> resolveJob(ToolContext ctx, @Nullable String job) throws ToolException {
        String name = trimSlashes(job);
        if (name.isEmpty()) {
            return ctx.requireRun().getParent();
        }
        Job<?, ?> found;
        try {
            found = Jenkins.get().getItemByFullName(name, Job.class);
        } catch (AccessDeniedException e) {
            found = null;
        }
        if (found == null) {
            throw new ToolException("There is no job named '" + name + "' that this build can see. Use the full name,"
                    + " with folders, such as folder/my-job.");
        }
        return found;
    }

    /**
     * @param ctx The calling build
     * @param job The full name of a job, or empty for the calling build's job
     * @param build A build number (optionally with a leading {@code #}), {@code last}, {@code lastFailed},
     *     {@code lastSuccessful}, {@code lastStable}, {@code lastUnstable}, {@code lastUnsuccessful} or
     *     {@code lastCompleted} (with or without a trailing {@code Build}), or empty for the calling build when the job
     *     is the calling build's, and the last build of any other job
     * @return The build
     * @throws ToolException If the job or the build doesn't exist or can't be seen
     */
    public static Run<?, ?> resolveRun(ToolContext ctx, @Nullable String job, @Nullable String build)
            throws ToolException {
        Job<?, ?> resolvedJob = resolveJob(ctx, job);
        String id = build == null ? "" : build.strip();
        Run<?, ?> calling = ctx.run();
        if (id.isEmpty()) {
            if (calling != null && calling.getParent() == resolvedJob) {
                return calling;
            }
            id = "last";
        }
        Run<?, ?> found = find(resolvedJob, id);
        if (found == null) {
            throw new ToolException("Job '" + resolvedJob.getFullName() + "' has no build '" + id + "'. Use a build"
                    + " number, or one of last, lastFailed, lastSuccessful, lastStable, lastUnstable, lastUnsuccessful"
                    + " or lastCompleted.");
        }
        return found;
    }

    private static @Nullable Run<?, ?> find(Job<?, ?> job, String id) throws ToolException {
        String number = id.startsWith("#") ? id.substring(1) : id;
        if (!number.isEmpty() && number.chars().allMatch(Character::isDigit)) {
            try {
                return job.getBuildByNumber(Integer.parseInt(number));
            } catch (NumberFormatException e) {
                throw new ToolException("The build number '" + id + "' is too large.");
            }
        }
        String permalink = id.toLowerCase(Locale.ROOT);
        if (permalink.endsWith("build")) {
            permalink = permalink.substring(0, permalink.length() - "build".length());
        }
        return switch (permalink) {
            case "last" -> job.getLastBuild();
            case "lastfailed" -> job.getLastFailedBuild();
            case "lastsuccessful" -> job.getLastSuccessfulBuild();
            case "laststable" -> job.getLastStableBuild();
            case "lastunstable" -> job.getLastUnstableBuild();
            case "lastunsuccessful" -> job.getLastUnsuccessfulBuild();
            case "lastcompleted" -> job.getLastCompletedBuild();
            default ->
                throw new ToolException("'" + id + "' is not a build. Use a build number, or one of last,"
                        + " lastFailed, lastSuccessful, lastStable, lastUnstable, lastUnsuccessful or lastCompleted.");
        };
    }

    private static String trimSlashes(@Nullable String job) {
        if (job == null) {
            return "";
        }
        String name = job.strip();
        int start = 0;
        int end = name.length();
        while (start < end && name.charAt(start) == '/') {
            start++;
        }
        while (end > start && name.charAt(end - 1) == '/') {
            end--;
        }
        return name.substring(start, end);
    }
}
