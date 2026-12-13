package qupath.ext.claude;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Runs colibri (https://github.com/JustVugg/colibri), a local inference engine that keeps hot MoE experts on the
 * GPU, warm ones in RAM and cold ones on disk, so large models run on modest machines. The extension talks to its
 * OpenAI-compatible server; this class starts and stops that server and imports Ollama's GGUF models into it.
 */
final class Colibri {

    /** GGUF architectures {@code coli import} accepts (colibri docs/gguf.md, v2.4). */
    static final Set<String> SUPPORTED_ARCHITECTURES = Set.of(
            "qwen35moe", "qwen35", "qwen3moe", "qwen3", "flint", "muse-spark", "lfm3", "qwen4exp", "qwen4moe",
            "deepseek4", "deepseek41", "inkling", "inkling2", "inkling2_loop", "glm5-next", "glm-dsa",
            "mistral-large4", "mimo2", "olmoe", "kimi-k3");

    private static volatile Process server;

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(Colibri::stopManagedServer, "colibri-shutdown"));
    }

    private Colibri() {}

    private static boolean windows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }

    /** The {@code coli} launcher inside a colibri checkout, or null if the folder isn't one. */
    static Path launcher(Path colibriDir) {
        if (colibriDir == null)
            return null;
        var coli = colibriDir.resolve("c").resolve(windows() ? "coli.cmd" : "coli");
        return Files.isRegularFile(coli) ? coli : null;
    }

    /** ~/colibri, where colibri's own instructions clone it, if it's there. */
    static Path defaultDir() {
        var dir = Path.of(System.getProperty("user.home"), "colibri");
        return launcher(dir) != null ? dir : null;
    }

    static boolean managedServerRunning() {
        var p = server;
        return p != null && p.isAlive();
    }

    private static ProcessBuilder coli(Path colibriDir, List<String> args) {
        var cmd = new ArrayList<String>();
        cmd.add(launcher(colibriDir).toString());
        cmd.addAll(args);
        var pb = new ProcessBuilder(cmd).directory(colibriDir.toFile()).redirectErrorStream(true);
        if (!windows()) {
            // A GUI-launched QuPath often lacks Homebrew/user paths, and coli needs python3
            String home = System.getProperty("user.home");
            String path = pb.environment().getOrDefault("PATH", "/usr/bin:/bin");
            pb.environment().put("PATH", home + "/.local/bin:/opt/homebrew/bin:/usr/local/bin:" + path);
        }
        return pb;
    }

    /** Run a coli command to completion, passing its output to {@code log}; returns the exit code. */
    static int run(Path colibriDir, List<String> args, Consumer<String> log) throws IOException, InterruptedException {
        var p = coli(colibriDir, args).start();
        pipe(p, log);
        return p.waitFor();
    }

    /**
     * Start the server: {@code coli serve --model DIR} for an imported model (kept as a child of QuPath and stopped
     * when QuPath exits), or {@code coli start} for the model colibri's own setup configured.
     */
    static void start(Path colibriDir, Path modelDir, int port, Consumer<String> log) throws IOException, InterruptedException {
        if (modelDir != null) {
            stopManagedServer();
            var p = coli(colibriDir, List.of("serve", "--model", modelDir.toString(), "--port", Integer.toString(port))).start();
            server = p;
            var t = new Thread(() -> pipe(p, log), "colibri-server-log");
            t.setDaemon(true);
            t.start();
        } else {
            int code = run(colibriDir, List.of("start", "--background", "--no-browser", "--no-ui"), log);
            if (code != 0)
                throw new IOException("coli start exited with code " + code);
        }
    }

    static void stop(Path colibriDir, Consumer<String> log) throws IOException, InterruptedException {
        stopManagedServer();
        if (colibriDir != null && launcher(colibriDir) != null)
            run(colibriDir, List.of("stop"), log);
    }

    static void stopManagedServer() {
        var p = server;
        server = null;
        if (p != null && p.isAlive()) {
            p.descendants().forEach(ProcessHandle::destroy);
            p.destroy();
        }
    }

    /**
     * Make a colibri model directory from the GGUF file Ollama stores for a model. colibri needs a .gguf name, so
     * the blob is linked (not copied) under {@code importsDir}.
     */
    static Path importGguf(Path colibriDir, Path blob, String name, Path importsDir, Consumer<String> log)
            throws IOException, InterruptedException {
        Files.createDirectories(importsDir);
        String safe = name.replaceAll("[^A-Za-z0-9._-]+", "-");
        var link = importsDir.resolve(safe + ".gguf");
        var out = importsDir.resolve(safe);
        if (!Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createSymbolicLink(link, blob);
            } catch (IOException | UnsupportedOperationException e) {
                // Windows without symlink rights: a hard link works on the same drive
                Files.createLink(link, blob);
            }
        }
        log.accept("[colibri] coli import --out " + out + " " + link + "\n");
        int code = run(colibriDir, List.of("import", "--out", out.toString(), link.toString()), log);
        if (code != 0)
            throw new IOException("coli import exited with code " + code);
        return out;
    }

    private static void pipe(Process p, Consumer<String> log) {
        try (var r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null)
                log.accept("[colibri] " + line + "\n");
        } catch (IOException ignored) {
        }
    }
}
