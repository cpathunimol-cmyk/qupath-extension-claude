package qupath.ext.claude;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Minimal clients for local model servers: Ollama's native API (so the context window can be sized to the prompt)
 * and the OpenAI-compatible API that colibri serves.
 */
final class LocalLlm {

    /** A model offered by a local server; {@code vision} and {@code thinking} are null when the server doesn't say. */
    record ModelInfo(String id, Boolean vision, Boolean thinking) {
        String label() {
            return Boolean.TRUE.equals(vision) ? id + "  (vision)" : id;
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private LocalLlm() {}

    static String trimUrl(String url) {
        url = url == null ? "" : url.trim();
        while (url.endsWith("/"))
            url = url.substring(0, url.length() - 1);
        if (url.endsWith("/v1"))
            url = url.substring(0, url.length() - 3);
        return url;
    }

    private static JsonObject getJson(String url) throws IOException, InterruptedException {
        var req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).GET().build();
        var res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200)
            throw new IOException("HTTP " + res.statusCode() + " from " + url + ": " + abbreviate(res.body()));
        return JsonParser.parseString(res.body()).getAsJsonObject();
    }

    private static JsonObject postJson(String url, JsonObject body, Duration timeout) throws IOException, InterruptedException {
        var req = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200)
            throw new IOException("HTTP " + res.statusCode() + " from " + url + ": " + abbreviate(res.body()));
        return JsonParser.parseString(res.body()).getAsJsonObject();
    }

    static boolean isUp(String baseUrl, boolean ollama) {
        try {
            getJson(trimUrl(baseUrl) + (ollama ? "/api/version" : "/v1/models"));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Ollama models that can chat (embedding-only models are left out). */
    static List<ModelInfo> listOllama(String baseUrl) throws IOException, InterruptedException {
        var json = getJson(trimUrl(baseUrl) + "/api/tags");
        var out = new ArrayList<ModelInfo>();
        for (var e : json.getAsJsonArray("models")) {
            var m = e.getAsJsonObject();
            var caps = new ArrayList<String>();
            if (m.has("capabilities"))
                m.getAsJsonArray("capabilities").forEach(c -> caps.add(c.getAsString()));
            if (!caps.isEmpty() && !caps.contains("completion"))
                continue;
            out.add(new ModelInfo(m.get("name").getAsString(), caps.isEmpty() ? null : caps.contains("vision"),
                    caps.isEmpty() ? null : caps.contains("thinking")));
        }
        return out;
    }

    /** Models served by an OpenAI-compatible server such as colibri. */
    static List<ModelInfo> listOpenAi(String baseUrl) throws IOException, InterruptedException {
        var json = getJson(trimUrl(baseUrl) + "/v1/models");
        var out = new ArrayList<ModelInfo>();
        for (var e : json.getAsJsonArray("data"))
            out.add(new ModelInfo(e.getAsJsonObject().get("id").getAsString(), null, null));
        return out;
    }

    /** Ollama's description of one model: architecture, file format and the blob its weights live in. */
    static JsonObject showOllama(String baseUrl, String model) throws IOException, InterruptedException {
        var body = new JsonObject();
        body.addProperty("model", model);
        return postJson(trimUrl(baseUrl) + "/api/show", body, Duration.ofSeconds(30));
    }

    /**
     * Chat through Ollama's native API, streaming the answer to {@code onText}. The context window is sized to the
     * prompt, because Ollama otherwise truncates long prompts silently.
     */
    static String chatOllama(String baseUrl, String model, String system, String user, byte[] png, Boolean think,
                             Consumer<String> onText, Consumer<String> onStatus) throws IOException, InterruptedException {
        var userMsg = new JsonObject();
        userMsg.addProperty("role", "user");
        userMsg.addProperty("content", user);
        if (png != null) {
            var images = new JsonArray();
            images.add(Base64.getEncoder().encodeToString(png));
            userMsg.add("images", images);
        }
        var messages = new JsonArray();
        messages.add(message("system", system));
        messages.add(userMsg);

        var options = new JsonObject();
        options.addProperty("num_ctx", contextFor(system.length() + user.length(), png != null));
        var body = new JsonObject();
        body.addProperty("model", model);
        body.addProperty("stream", true);
        body.add("messages", messages);
        body.add("options", options);
        if (think != null)
            body.addProperty("think", think);

        var full = new StringBuilder();
        boolean[] thinkingShown = {false};
        streamLines(trimUrl(baseUrl) + "/api/chat", body, line -> {
            var json = JsonParser.parseString(line).getAsJsonObject();
            if (json.has("error"))
                throw new IllegalStateException(json.get("error").getAsString());
            var msg = json.getAsJsonObject("message");
            if (msg == null)
                return;
            if (msg.has("thinking") && !msg.get("thinking").getAsString().isEmpty() && !thinkingShown[0]) {
                thinkingShown[0] = true;
                onStatus.accept("[thinking...]\n");
            }
            if (msg.has("content")) {
                String text = msg.get("content").getAsString();
                full.append(text);
                onText.accept(text);
            }
        });
        return full.toString();
    }

    /** Chat through an OpenAI-compatible server (colibri), streaming the answer to {@code onText}. */
    static String chatOpenAi(String baseUrl, String model, String system, String user, byte[] png, boolean think,
                             Consumer<String> onText, Consumer<String> onStatus) throws IOException, InterruptedException {
        var parts = new JsonArray();
        var textPart = new JsonObject();
        textPart.addProperty("type", "text");
        textPart.addProperty("text", user);
        parts.add(textPart);
        if (png != null) {
            var url = new JsonObject();
            url.addProperty("url", "data:image/png;base64," + Base64.getEncoder().encodeToString(png));
            var imagePart = new JsonObject();
            imagePart.addProperty("type", "image_url");
            imagePart.add("image_url", url);
            parts.add(imagePart);
        }
        var userMsg = new JsonObject();
        userMsg.addProperty("role", "user");
        userMsg.add("content", parts);
        var messages = new JsonArray();
        messages.add(message("system", system));
        messages.add(userMsg);

        var body = new JsonObject();
        body.addProperty("model", model);
        body.addProperty("stream", true);
        body.add("messages", messages);
        // colibri's switch for reasoning models (Qwen3.x, GLM-5); thinking on a CPU can take minutes
        body.addProperty("enable_thinking", think);

        var full = new StringBuilder();
        boolean[] thinkingShown = {false};
        streamLines(trimUrl(baseUrl) + "/v1/chat/completions", body, line -> {
            if (!line.startsWith("data:"))
                return;
            String data = line.substring(5).trim();
            if (data.equals("[DONE]") || data.isEmpty())
                return;
            var json = JsonParser.parseString(data).getAsJsonObject();
            if (json.has("error"))
                throw new IllegalStateException(json.get("error").toString());
            var choices = json.getAsJsonArray("choices");
            if (choices == null || choices.isEmpty())
                return;
            var delta = choices.get(0).getAsJsonObject().getAsJsonObject("delta");
            if (delta != null && delta.has("reasoning_content") && !delta.get("reasoning_content").isJsonNull()
                    && !delta.get("reasoning_content").getAsString().isEmpty() && !thinkingShown[0]) {
                thinkingShown[0] = true;
                onStatus.accept("[thinking...]\n");
            }
            if (delta != null && delta.has("content") && !delta.get("content").isJsonNull()) {
                String text = delta.get("content").getAsString();
                full.append(text);
                onText.accept(text);
            }
        });
        return full.toString();
    }

    private static JsonObject message(String role, String content) {
        var m = new JsonObject();
        m.addProperty("role", role);
        m.addProperty("content", content);
        return m;
    }

    /** Roughly 3.5 characters a token, room for an image and a reply, rounded up to a power of two. */
    private static int contextFor(int chars, boolean image) {
        int need = chars * 2 / 7 + (image ? 1500 : 0) + 2048;
        int ctx = 4096;
        while (ctx < need && ctx < 32768)
            ctx *= 2;
        return ctx;
    }

    private static void streamLines(String url, JsonObject body, Consumer<String> onLine) throws IOException, InterruptedException {
        var req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        HttpResponse<java.io.InputStream> res;
        try {
            res = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
        } catch (java.net.ConnectException e) {
            throw new IOException("can't reach " + url + " - is the server running?", e);
        }
        try (var reader = new BufferedReader(new InputStreamReader(res.body(), StandardCharsets.UTF_8))) {
            if (res.statusCode() != 200) {
                var sb = new StringBuilder();
                String l;
                while ((l = reader.readLine()) != null)
                    sb.append(l).append('\n');
                throw new IOException("HTTP " + res.statusCode() + " from " + url + ": " + abbreviate(sb.toString()));
            }
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank())
                    continue;
                try {
                    onLine.accept(line);
                } catch (IllegalStateException e) {
                    throw new IOException(e.getMessage(), e);
                }
            }
        }
    }

    private static String abbreviate(String s) {
        s = s == null ? "" : s.strip();
        return s.length() > 400 ? s.substring(0, 400) + "..." : s;
    }
}
