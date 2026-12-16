package qupath.ext.claude;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Adds the import lines that generated scripts often leave out. QuPath imports its own core classes by default, but
 * not ImageJ's, and a system prompt cannot guarantee that a model writes them.
 */
final class ScriptImports {

    private static final Map<String, String> KNOWN = new LinkedHashMap<>();

    static {
        add("ij", "IJ", "ImagePlus", "ImageStack");
        add("ij.process", "ImageProcessor", "ByteProcessor", "ShortProcessor", "FloatProcessor", "ColorProcessor",
                "ImageStatistics", "AutoThresholder", "FloodFiller");
        add("ij.gui", "Roi", "PolygonRoi", "ShapeRoi", "PointRoi", "OvalRoi", "Wand");
        add("ij.measure", "Calibration", "Measurements", "ResultsTable");
        add("ij.plugin", "Duplicator", "ImageCalculator");
        add("ij.plugin.filter", "ThresholdToSelection", "RankFilters", "GaussianBlur", "ParticleAnalyzer", "EDM",
                "Binary", "BackgroundSubtracter", "MaximumFinder");
    }

    // Comments and string literals, where a class name is only text
    private static final Pattern NOT_CODE = Pattern.compile(
            "(?s)/\\*.*?\\*/|//[^\\n]*|\"\"\".*?\"\"\"|'''.*?'''|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'");

    private static final Pattern IMPORT_LINE = Pattern.compile("(?m)^[ \\t]*import[ \\t]+[^\\n]*(?:\\n|$)");

    private ScriptImports() {
    }

    private static void add(String pkg, String... names) {
        for (var name : names)
            KNOWN.put(name, "import " + pkg + "." + name);
    }

    /** The import lines the script needs and does not have. */
    static List<String> missing(String script) {
        var bare = NOT_CODE.matcher(script).replaceAll(" ");
        var imports = IMPORT_LINE.matcher(bare).results().map(r -> r.group().strip()).toList();
        var body = IMPORT_LINE.matcher(bare).replaceAll("");
        var result = new ArrayList<String>();
        KNOWN.forEach((name, line) -> {
            var pkg = line.substring(0, line.lastIndexOf('.'));
            boolean imported = imports.stream().map(i -> i.replace(";", "").strip())
                    .anyMatch(i -> i.equals(pkg + ".*") || i.endsWith("." + name) || i.endsWith(" as " + name));
            // Used on its own: not a member (a.Name), not declared by the script itself
            boolean used = Pattern.compile("(?<![\\w.$])" + name + "(?![\\w$])").matcher(body).find();
            boolean declared = Pattern.compile("\\b(class|interface|enum|def|var)[ \\t]+" + name + "\\b")
                    .matcher(body).find();
            if (used && !imported && !declared)
                result.add(line);
        });
        return result;
    }

    /** The script with the lines added before its first import, or at the top if it has none. */
    static String addImports(String script, List<String> lines) {
        if (lines.isEmpty())
            return script;
        var first = IMPORT_LINE.matcher(script);
        int at = first.find() ? first.start() : 0;
        return script.substring(0, at) + String.join("\n", lines) + "\n" + script.substring(at);
    }
}
