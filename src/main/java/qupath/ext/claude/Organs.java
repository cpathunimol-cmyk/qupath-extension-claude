package qupath.ext.claude;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.google.gson.JsonParser;
import com.google.gson.Gson;

/** Which organ a request is about, which workspace serves it, and the organ's local cards. */
final class Organs {

    /** {@code organ} and {@code slug} are null when unknown; a null slug means the user has to choose. */
    record Choice(String organ, String slug, String reason) {}

    /** About what fits beside an image and retrieved passages in a 16k-token context window. */
    static final int CARD_BUDGET = 22_000;

    /** Words of a request that say nothing about which card is wanted. */
    private static final java.util.Set<String> GENERIC = java.util.Set.of(
            "describe", "description", "histological", "histology", "features", "feature", "visible", "region",
            "give", "short", "differential", "diagnosis", "this", "that", "with", "what", "which", "image", "attached",
            "please", "there", "from", "case", "descrivi", "questa", "immagine", "regione", "diagnosi",
            "differenziale", "quali", "sono", "nella", "della");

    private Organs() {}

    static String normalize(String organ) {
        return organ == null ? "" : organ.strip().toLowerCase().replaceAll("[\\s_]+", "-");
    }

    static Map<String, String> parseMapping(String json) {
        var map = new LinkedHashMap<String, String>();
        try {
            JsonParser.parseString(json).getAsJsonObject().entrySet()
                    .forEach(e -> map.put(e.getKey(), e.getValue().getAsString()));
        } catch (RuntimeException ignored) {
            // empty or unreadable preference: no mapping yet
        }
        return map;
    }

    static String toJson(Map<String, String> mapping) {
        return new Gson().toJson(mapping);
    }

    /** Add workspaces named organ-* for organs that aren't mapped yet. */
    static Map<String, String> autoFill(Map<String, String> mapping, List<AnythingLlm.Workspace> workspaces) {
        var out = new LinkedHashMap<>(mapping);
        for (var w : workspaces)
            if (w.name().strip().toLowerCase().startsWith("organ-")) {
                String organ = normalize(w.name().strip().substring("organ-".length()));
                if (!organ.isEmpty())
                    out.putIfAbsent(organ, w.slug());
            }
        return out;
    }

    /** The organs among {@code organWords} that the text names. */
    static List<String> detect(String text, Map<String, List<String>> organWords) {
        var out = new ArrayList<String>();
        organWords.forEach((organ, words) -> {
            if (words.stream().anyMatch(w -> ClaudeStage.startsAWord(text, w)))
                out.add(organ);
        });
        return out;
    }

    /**
     * Manual selection, then image metadata, then names in the request, image or project. Anything unclear, or an organ
     * without a workspace, is left to the user: never another organ's workspace.
     */
    static Choice resolve(String manual, String metadata, String nameHints, Map<String, List<String>> organWords,
                          Map<String, String> mapping) {
        String organ = null;
        String how = null;
        if (manual != null && !manual.isBlank()) {
            organ = normalize(manual);
            how = "selected by you";
        } else if (metadata != null && !metadata.isBlank()) {
            var known = detect(metadata, organWords);
            organ = known.size() == 1 ? known.get(0) : normalize(metadata);
            how = "from image metadata";
        } else {
            var found = detect(nameHints, organWords);
            if (found.size() > 1)
                return new Choice(null, null, "several organs named: " + String.join(", ", found));
            if (found.size() == 1) {
                organ = found.get(0);
                how = "from the request, image or project name";
            }
        }
        if (organ == null)
            return new Choice(null, null, "organ unknown");
        String slug = mapping.get(organ);
        return slug == null || slug.isBlank()
                ? new Choice(organ, null, "no workspace mapped for " + organ)
                : new Choice(organ, slug, how);
    }

    /**
     * The pathology SKILL.md plus as many of the organ's cards as fit, best match for {@code query} first. The
     * organ's folder is references/&lt;organ&gt;/; every .md under it except INDEX.md is a card.
     */
    static AnythingLlm.Cards cards(Path pathologySkill, String organ, String query, int budget) {
        var sb = new StringBuilder();
        String skill = read(pathologySkill.resolve("SKILL.md"));
        if (!skill.isEmpty())
            sb.append("## qupath-pathology/SKILL.md\n").append(skill);
        if (organ == null)
            return new AnythingLlm.Cards(sb.toString(), 0, 0);
        var folder = pathologySkill.resolve("references").resolve(organ);
        if (!Files.isDirectory(folder))
            return new AnythingLlm.Cards(sb.toString(), 0, 0);

        record Card(String text, int score) {}
        var words = new ArrayList<String>();
        for (var w : query.toLowerCase().split("[^\\p{L}\\p{N}]+"))
            if (w.length() >= 4 && !GENERIC.contains(w) && !words.contains(w))
                words.add(w);
        var cards = new ArrayList<Card>();
        try (var files = Files.walk(folder)) {
            for (var f : files.sorted().toList()) {
                String name = f.getFileName().toString();
                if (!name.endsWith(".md") || name.equals("INDEX.md") || !Files.isRegularFile(f))
                    continue;
                String text = read(f);
                String title = (name + " " + text.lines().findFirst().orElse("")).toLowerCase();
                String body = text.toLowerCase();
                int score = 0;
                for (var w : words) {
                    // stems, so "villi" finds "villus" and "villous"
                    var p = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(w.substring(0, Math.min(w.length(), 5))));
                    if (p.matcher(title).find())
                        score += 10;
                    if (p.matcher(body).find())
                        score += 1;
                }
                cards.add(new Card(text, score));
            }
        } catch (IOException ignored) {
        }
        cards.sort(Comparator.comparingInt(Card::score).reversed());

        // An organ folder may hold only an index with one line per entity
        if (cards.isEmpty()) {
            String index = read(folder.resolve("INDEX.md"));
            int room = Math.max(0, budget - sb.length());
            sb.append("\n\n## references/").append(organ).append("/INDEX.md\n")
              .append(index.length() > room ? index.substring(0, room) + "\n[... truncated]" : index);
            return new AnythingLlm.Cards(sb.toString(), 0, 0);
        }
        int used = 0;
        for (var card : cards) {
            // a card that shares nothing with the request would be an arbitrary pick
            if (card.score() == 0 || sb.length() + card.text().length() + 2 > budget)
                continue;
            sb.append("\n\n").append(card.text());
            used++;
        }
        return new AnythingLlm.Cards(sb.toString(), used, cards.size());
    }

    private static String read(Path f) {
        try {
            return Files.isRegularFile(f) ? Files.readString(f) : "";
        } catch (IOException e) {
            return "";
        }
    }
}
