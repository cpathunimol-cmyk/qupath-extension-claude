package qupath.ext.claude;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Client for AnythingLLM's developer API. The workspace decides the model and retrieves the passages; nothing here
 * chooses a model.
 */
final class AnythingLlm {

    record Workspace(String slug, String name) {}

    /** {@code documents} is -1 when the server doesn't list them. */
    record WorkspaceInfo(String slug, String model, int documents) {}

    /** A retrieved passage; {@code score} is NaN when the server gives none (pinned documents). */
    record Source(String title, String text, double score) {}

    record Reply(String text, List<Source> sources) {}

    /** The answer to show, with a warning label (empty when retrieval supported it). */
    record Outcome(Reply reply, String label) {}

    /** Local reference cards: the text to paste and how many of the organ's cards it holds. */
    record Cards(String text, int used, int total) {}

    interface Chat {
        Reply send(String message) throws IOException, InterruptedException;
    }

    private final String base;
    private final String apiKey;
    // HTTP/1.1 is required: AnythingLLM answers Java's default HTTP/2 upgrade request with 400 Bad Request
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    AnythingLlm(String baseUrl, String apiKey, boolean allowRemote) throws IOException {
        this.base = LocalLlm.trimUrl(baseUrl).replaceAll("/api$", "");
        if (apiKey == null || apiKey.isBlank())
            throw new IOException("no AnythingLLM API key - open 'AnythingLLM settings...'");
        URI uri;
        try {
            uri = URI.create(base);
        } catch (IllegalArgumentException e) {
            throw new IOException("not a valid address: " + base, e);
        }
        if (uri.getHost() == null || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())))
            throw new IOException("not a valid address: " + base);
        if (!allowRemote && !isLocal(uri.getHost()))
            throw new IOException(uri.getHost() + " is not this computer - allow remote servers in 'AnythingLLM settings...'");
        this.apiKey = apiKey.trim();
    }

    static boolean isLocal(String host) {
        return host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost") || host.equals("[::1]");
    }

    List<Workspace> workspaces() throws IOException, InterruptedException {
        var out = new ArrayList<Workspace>();
        for (var e : call("/workspaces", null).getAsJsonArray("workspaces")) {
            var w = e.getAsJsonObject();
            out.add(new Workspace(string(w, "slug"), string(w, "name")));
        }
        return out;
    }

    WorkspaceInfo workspace(String slug) throws IOException, InterruptedException {
        JsonElement w = call("/workspace/" + slug, null).get("workspace");
        if (w != null && w.isJsonArray())
            w = w.getAsJsonArray().isEmpty() ? null : w.getAsJsonArray().get(0);
        if (w == null || !w.isJsonObject())
            throw new IOException("AnythingLLM has no workspace '" + slug + "'");
        var o = w.getAsJsonObject();
        return new WorkspaceInfo(slug, string(o, "chatModel"),
                o.has("documents") && o.get("documents").isJsonArray() ? o.getAsJsonArray("documents").size() : -1);
    }

    Reply chat(String slug, String message, byte[] png) throws IOException, InterruptedException {
        var body = new JsonObject();
        body.addProperty("message", message);
        body.addProperty("mode", "chat");
        // New every time: without a sessionId, API chats share one history and a case leaks into the next
        body.addProperty("sessionId", "qupath-" + UUID.randomUUID());
        if (png != null) {
            var image = new JsonObject();
            image.addProperty("name", "region.png");
            image.addProperty("mime", "image/png");
            image.addProperty("contentString", "data:image/png;base64," + Base64.getEncoder().encodeToString(png));
            var attachments = new JsonArray();
            attachments.add(image);
            body.add("attachments", attachments);
        }
        return parseReply(call("/workspace/" + slug + "/chat", body));
    }

    static Reply parseReply(JsonObject json) throws IOException {
        String error = string(json, "error");
        if (!error.isEmpty() && !error.equals("null") && !error.equals("false"))
            throw new IOException("AnythingLLM: " + error);
        String text = string(json, "textResponse").replaceAll("(?s)<think>.*?</think>", "").strip();
        if (text.isEmpty())
            throw new IOException("AnythingLLM returned an empty answer");
        var sources = new ArrayList<Source>();
        if (json.has("sources") && json.get("sources").isJsonArray())
            for (var e : json.getAsJsonArray("sources")) {
                var s = e.getAsJsonObject();
                String chunk = string(s, "text").isEmpty() ? string(s, "chunk") : string(s, "text");
                double score = s.has("score") && s.get("score").isJsonPrimitive()
                        ? s.get("score").getAsDouble() : Double.NaN;
                sources.add(new Source(string(s, "title"),
                        chunk.replaceAll("(?s)<document_metadata>.*?</document_metadata>", "").strip(), score));
            }
        return new Reply(text, sources);
    }

    /**
     * Ask, and paste local cards only when the workspace has no documents or nothing relevant enough was retrieved.
     *
     * @param cards    the organ's local cards, or null if none may be used for this request (code requests)
     * @param labelled false for code requests, which don't need retrieved sources
     */
    static Outcome answer(Chat chat, String message, Supplier<Cards> cards, int documents, double minScore,
                          boolean fallback, boolean labelled) throws IOException, InterruptedException {
        if (!labelled)
            return new Outcome(chat.send(message), "");
        Reply first = null;
        if (documents != 0) {
            first = chat.send(message);
            boolean relevant = first.sources().stream()
                    .anyMatch(s -> Double.isNaN(s.score()) || s.score() >= minScore);
            if (relevant)
                return new Outcome(first, "");
        }
        Cards local = fallback ? cards.get() : null;
        boolean unmatched = local != null && local.total() > 0 && local.used() == 0;
        if (local == null || local.text().isEmpty() || unmatched) {
            String why = !fallback ? "the card fallback is off" : unmatched
                    ? "no local card matched the question (name the lesion or feature)"
                    : "no local pathology cards for this organ";
            return new Outcome(first != null ? first : chat.send(message),
                    "No retrieved sources, and " + why + ": answer not backed by references");
        }
        var reply = chat.send(message + "\n\nLOCAL REFERENCE CARDS (nothing relevant was retrieved; cite a card by its"
                + " title in square brackets instead of [CONTEXT n])\n" + local.text());
        String count = local.total() == 0 ? "skill instructions only, no cards for this organ"
                : local.used() + " of " + local.total() + " cards";
        return new Outcome(reply, "No retrieved sources: answer based on local cards (" + count + ")");
    }

    private JsonObject call(String path, JsonObject body) throws IOException, InterruptedException {
        String url = base + "/api/v1" + path;
        var req = HttpRequest.newBuilder(URI.create(url))
                .timeout(body == null ? Duration.ofSeconds(20) : Duration.ofMinutes(15))
                .header("Authorization", "Bearer " + apiKey);
        if (body != null)
            req.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        HttpResponse<String> res;
        try {
            res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        } catch (java.net.ConnectException e) {
            throw new IOException("can't reach " + base + " - is AnythingLLM running?", e);
        }
        if (res.statusCode() == 403)
            throw new IOException("AnythingLLM refused the API key (403)");
        if (res.statusCode() != 200) {
            String b = res.body().strip();
            throw new IOException("HTTP " + res.statusCode() + " from " + url + ": "
                    + (b.length() > 400 ? b.substring(0, 400) + "..." : b));
        }
        try {
            return JsonParser.parseString(res.body()).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException(url + " did not return JSON - is this the AnythingLLM address?", e);
        }
    }

    private static String string(JsonObject o, String name) {
        var e = o.get(name);
        return e == null || e.isJsonNull() ? "" : e.isJsonPrimitive() ? e.getAsString() : e.toString();
    }
}
