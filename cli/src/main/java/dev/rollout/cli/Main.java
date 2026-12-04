package dev.rollout.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * {@code rollout-cli plan|apply DIR [--prune] [--actor NAME]}: compares the YAML files in DIR with the server, and
 * with {@code apply} makes the server match them. The server is {@code ROLLOUT_URL} (default http://localhost:8080),
 * with the admin token in {@code ROLLOUT_ADMIN_TOKEN}. In CI, run plan on merge requests and apply on the main
 * branch, with the commit as the actor ({@code --actor "git $COMMIT"}) so the audit log says which commit made each
 * change.
 *
 * <p>Exit status: 0 done; 1 invalid files, refused change or server error; 2 wrong arguments.
 */
public final class Main {

    static final String USAGE = "usage: rollout-cli plan|apply DIR [--prune] [--actor NAME]";

    public static void main(String[] args) {
        System.exit(run(args, System.getenv(), System.out, System.err));
    }

    static int run(String[] args, Map<String, String> env, PrintStream out, PrintStream err) {
        String command = null;
        Path dir = null;
        boolean prune = false;
        String actor = "flags-as-code";
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--prune" -> prune = true;
                case "--actor" -> {
                    if (++i == args.length) return usage(err);
                    actor = args[i];
                }
                default -> {
                    if (command == null) command = args[i];
                    else if (dir == null) dir = Path.of(args[i]);
                    else return usage(err);
                }
            }
        }
        if (dir == null || !List.of("plan", "apply").contains(command)) return usage(err);
        if (!Files.isDirectory(dir)) {
            err.println(dir + " is not a directory");
            return 2;
        }
        String token = env.get("ROLLOUT_ADMIN_TOKEN");
        if (token == null || token.isBlank()) {
            err.println("set ROLLOUT_ADMIN_TOKEN to the server's admin token");
            return 2;
        }
        AdminClient client = new AdminClient(env.getOrDefault("ROLLOUT_URL", "http://localhost:8080"), token, actor);
        try {
            FlagFiles.Desired desired = FlagFiles.load(dir);
            Sync.Plan plan = Sync.plan(desired, client.flags(), client.segments(), prune);
            if (!plan.problems().isEmpty()) {
                err.println("The files cannot be applied:");
                plan.problems().forEach(p -> err.println("  " + p));
                return 1;
            }
            String unchanged = plural(plan.unchangedFlags(), "flag") + " and "
                    + plural(plan.unchangedSegments(), "segment") + " unchanged";
            if (command.equals("plan")) {
                Sync.describe(plan).forEach(out::println);
                out.println(plural(plan.changes().size(), "change") + " to apply; " + unchanged + ".");
                return 0;
            }
            int done = Sync.apply(plan, client, out::println);
            out.println(done + " of " + plural(plan.changes().size(), "change") + " applied; " + unchanged + ".");
            return done == plan.changes().size() ? 0 : 1;
        } catch (FlagFiles.Invalid e) {
            err.println("The files cannot be read:");
            e.problems().forEach(p -> err.println("  " + p));
            return 1;
        } catch (AdminClient.Refused | IOException e) {
            err.println("The server could not be read: " + e.getMessage());
            return 1;
        }
    }

    private static int usage(PrintStream err) {
        err.println(USAGE);
        return 2;
    }

    private static String plural(int n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }
}
