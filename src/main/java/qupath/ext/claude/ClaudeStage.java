package qupath.ext.claude;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.prefs.PathPrefs;
import qupath.lib.gui.scripting.ScriptEditor;
import qupath.lib.gui.tools.GuiTools;

/** Simple chat-style window that shells out to the {@code claude} CLI. */
public class ClaudeStage extends Stage {

    private static final Pattern GROOVY_BLOCK =
            Pattern.compile("```(?:groovy|java)?\\s*\\n(.*?)```", Pattern.DOTALL);

    private final QuPathGUI qupath;
    private final TextArea output = new TextArea();
    private final TextField input = new TextField();
    private final Button send = new Button("Send");
    private final Button openScript = new Button("Open last script in editor");
    private final CheckBox includeContext = new CheckBox("Include image/selection context");
    private final TextField claudePath = new TextField();
    private final javafx.scene.control.ComboBox<String> attach =
            new javafx.scene.control.ComboBox<>(javafx.collections.FXCollections.observableArrayList(
                    ATTACH_NONE, ATTACH_SELECTION, ATTACH_VIEWPORT));
    private final javafx.scene.control.SplitMenuButton skillsFolder = new javafx.scene.control.SplitMenuButton();
    private final Button exportMd = new Button("Export as Markdown");
    private final javafx.scene.control.ComboBox<String> modelChoice =
            new javafx.scene.control.ComboBox<>(javafx.collections.FXCollections.observableArrayList(
                    MODEL_DEFAULT, "sonnet", "opus", "fable", "haiku"));
    private final javafx.scene.control.Label modelLabel = new javafx.scene.control.Label();
    private final javafx.scene.control.Label modelCaption = new javafx.scene.control.Label("Model:");

    /** Where prompts go: the claude CLI, or a model served locally by Ollama or colibri. */
    private enum Backend {
        CLAUDE("Claude Code"), OLLAMA("Ollama (local)"), COLIBRI("colibri (local)"), ANYTHINGLLM("AnythingLLM (local)");
        private final String label;
        Backend(String label) {
            this.label = label;
        }
        @Override
        public String toString() {
            return label;
        }
    }
    private final javafx.scene.control.ComboBox<Backend> backendChoice =
            new javafx.scene.control.ComboBox<>(javafx.collections.FXCollections.observableArrayList(Backend.values()));
    private final TextField serverUrl = new TextField();
    private final Button refreshModels = new Button("\u21bb");
    private final javafx.scene.control.MenuButton colibriMenu = new javafx.scene.control.MenuButton("colibri");
    private final CheckBox think = new CheckBox("Think");
    private final AnythingPanel anything;
    private static final String ATTACH_SCREENSHOT = "Attach viewer screenshot";
    /** Code requests for AnythingLLM; narrower than CODE_REQUEST, which matches words like "annotation". */
    private static final Pattern SCRIPT_REQUEST =
            Pattern.compile("\\b(script\\w*|groovy|macro|code|codice|snippet)\\b", Pattern.CASE_INSENSITIVE);
    /** Local models by the label shown in the model list. */
    private final java.util.Map<String, LocalLlm.ModelInfo> localModels = new java.util.concurrent.ConcurrentHashMap<>();
    /** True while the model list is being refilled, so the refill isn't saved as the user's choice. */
    private boolean switchingModels;
    private volatile String lastScript;
    private volatile String lastPrompt;
    private volatile String lastResponse;
    private static final String ATTACH_NONE = "No image";
    private static final String ATTACH_SELECTION = "Attach selected region";
    private static final String ATTACH_VIEWPORT = "Attach current viewport";
    private static final int MAX_IMAGE_SIDE = 1568;
    private static final String MODEL_DEFAULT = "(CLI default)";
    private static final java.time.format.DateTimeFormatter FILE_STAMP =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss");

    private static final javafx.beans.property.StringProperty CLAUDE_CMD =
            PathPrefs.createPersistentPreference("ext.claude.command", "claude");
    private static final javafx.beans.property.StringProperty MODEL_PREF =
            PathPrefs.createPersistentPreference("ext.claude.model", MODEL_DEFAULT);
    /** Folder that contains the qupath-pathology and qupath-scripting skill folders (empty = not chosen yet). */
    private static final javafx.beans.property.StringProperty SKILLS_DIR_PREF =
            PathPrefs.createPersistentPreference("ext.claude.skillsDir", "");
    private static final String PATHOLOGY_SKILL = "qupath-pathology";
    private static final String SCRIPTING_SKILL = "qupath-scripting";
    private static final javafx.beans.property.StringProperty BACKEND_PREF =
            PathPrefs.createPersistentPreference("ext.claude.backend", Backend.CLAUDE.name());
    private static final javafx.beans.property.StringProperty OLLAMA_URL_PREF =
            PathPrefs.createPersistentPreference("ext.claude.ollamaUrl", "http://127.0.0.1:11434");
    private static final javafx.beans.property.StringProperty COLIBRI_URL_PREF =
            PathPrefs.createPersistentPreference("ext.claude.colibriUrl", "http://127.0.0.1:8000");
    private static final javafx.beans.property.StringProperty OLLAMA_MODEL_PREF =
            PathPrefs.createPersistentPreference("ext.claude.ollamaModel", "");
    private static final javafx.beans.property.StringProperty COLIBRI_MODEL_PREF =
            PathPrefs.createPersistentPreference("ext.claude.colibriModel", "");
    /** The colibri checkout (empty = look for ~/colibri). */
    private static final javafx.beans.property.StringProperty COLIBRI_DIR_PREF =
            PathPrefs.createPersistentPreference("ext.claude.colibriDir", "");
    /** A model imported from Ollama for colibri to serve (empty = the model colibri's own setup configured). */
    private static final javafx.beans.property.StringProperty COLIBRI_MODEL_DIR_PREF =
            PathPrefs.createPersistentPreference("ext.claude.colibriModelDir", "");
    private static final javafx.beans.property.BooleanProperty THINK_PREF =
            PathPrefs.createPersistentPreference("ext.claude.localThink", false);
    private static final Pattern CODE_REQUEST = Pattern.compile(
            "\\b(script\\w*|groovy|code|codice|macro|automat\\w*|batch|api|function|funzion\\w*|scrivi|write|count|conta"
            + "|export\\w*|esport\\w*|measure\\w*|misur\\w*|classif\\w*|detect\\w*|rilev\\w*|annotation\\w*"
            + "|annotazion\\w*|hierarchy|pathobject|roi)\\b", Pattern.CASE_INSENSITIVE);
    private static final javafx.beans.property.StringProperty EXPORT_DIR_PREF =
            PathPrefs.createPersistentPreference("ext.claude.exportDir",
                    java.nio.file.Path.of(System.getProperty("user.home"), "QuPath", "claude-notes").toString());

    public ClaudeStage(QuPathGUI qupath) {
        this.qupath = qupath;
        setTitle("QuPath LLM Assistant");
        initOwner(qupath.getStage());

        output.setEditable(false);
        output.setWrapText(true);
        input.setPromptText("Ask, e.g. 'write a script to count tumour cells per annotation'");
        HBox.setHgrow(input, Priority.ALWAYS);
        input.setOnAction(e -> send());
        send.setOnAction(e -> send());
        openScript.setDisable(true);
        openScript.setOnAction(e -> openInEditor());
        includeContext.setSelected(true);
        claudePath.textProperty().bindBidirectional(CLAUDE_CMD);
        claudePath.setPromptText("claude executable");

        attach.getSelectionModel().selectFirst();
        skillsFolder.setText("Skills folder");
        skillsFolder.setOnAction(e -> openSkillsFolder());
        var openItem = new javafx.scene.control.MenuItem("Open skills folder");
        openItem.setOnAction(e -> openSkillsFolder());
        var changeItem = new javafx.scene.control.MenuItem("Change skills folder...");
        changeItem.setOnAction(e -> {
            if (chooseSkillsDir() != null)
                openSkillsFolder();
        });
        var newSkillItem = new javafx.scene.control.MenuItem("Create a new skill...");
        newSkillItem.setOnAction(e -> createSkill());
        var newOrganItem = new javafx.scene.control.MenuItem("Add an organ to the pathology skill...");
        newOrganItem.setOnAction(e -> createOrgan());
        var guideItem = new javafx.scene.control.MenuItem("How to build your own skills");
        guideItem.setOnAction(e -> output.appendText(SKILLS_GUIDE_SHORT));
        skillsFolder.getItems().addAll(openItem, changeItem, new javafx.scene.control.SeparatorMenuItem(),
                newSkillItem, newOrganItem, guideItem);
        updateSkillsTooltip();
        exportMd.setDisable(true);
        exportMd.setTooltip(new javafx.scene.control.Tooltip("Saves the last response to " + EXPORT_DIR_PREF.get()));
        exportMd.setOnAction(e -> exportMarkdown());

        String savedModel = MODEL_PREF.get();
        modelChoice.setEditable(true);
        modelChoice.setValue(savedModel == null || savedModel.isBlank() ? MODEL_DEFAULT : savedModel);
        modelLabel.getStyleClass().add("label");
        updateModelLabel();
        modelChoice.valueProperty().addListener((obs, oldV, newV) -> {
            if (switchingModels)
                return;
            var backend = backendChoice.getValue();
            if (backend == Backend.ANYTHINGLLM)
                return;
            if (backend == Backend.CLAUDE)
                MODEL_PREF.set(newV == null ? MODEL_DEFAULT : newV);
            else
                modelPref(backend).set(newV == null ? "" : modelId(newV));
            updateModelLabel();
        });

        serverUrl.setPromptText("server address");
        serverUrl.setOnAction(e -> saveServerUrlAndRefresh());
        serverUrl.focusedProperty().addListener((obs, was, now) -> {
            if (!now)
                saveServerUrlAndRefresh();
        });
        refreshModels.setTooltip(new javafx.scene.control.Tooltip("Reload the models the local server offers"));
        refreshModels.setOnAction(e -> refreshLocalModels());
        buildColibriMenu();
        think.selectedProperty().bindBidirectional(THINK_PREF);
        think.setTooltip(new javafx.scene.control.Tooltip("Let reasoning models think before answering:"
                + " sometimes better, much slower (minutes on a CPU). Ignored by models that don't think."));
        Backend saved;
        try {
            saved = Backend.valueOf(BACKEND_PREF.get());
        } catch (Exception ex) {
            saved = Backend.CLAUDE;
        }
        anything = new AnythingPanel(this, anythingHost(), this::appendNow);
        anything.setOnWorkspaceModel(this::updateModelLabel);
        input.textProperty().addListener((obs, was, now) -> {
            if (backendChoice.getValue() == Backend.ANYTHINGLLM && !now.isEmpty())
                anything.typed(now);
        });
        qupath.imageDataProperty().addListener((obs, was, now) -> {
            if (backendChoice.getValue() == Backend.ANYTHINGLLM)
                anything.imageChanged();
        });
        backendChoice.setValue(saved);
        backendChoice.valueProperty().addListener((obs, oldV, newV) -> onBackendChanged(newV));
        onBackendChanged(saved);

        var top = new VBox(4,
                new HBox(8, new javafx.scene.control.Label("Backend:"), backendChoice,
                        modelCaption, modelChoice, refreshModels, think, colibriMenu),
                new HBox(8, includeContext, claudePath, serverUrl),
                anything.row,
                modelLabel);
        HBox.setHgrow(claudePath, Priority.ALWAYS);
        HBox.setHgrow(serverUrl, Priority.ALWAYS);
        for (var row : top.getChildren())
            if (row instanceof HBox box)
                box.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        var bottom = new VBox(6, anything.sourcesPane, new HBox(6, attach, skillsFolder, exportMd), new HBox(6, input, send), openScript,
                new javafx.scene.control.Label("Research use only - not a validated diagnostic tool."));
        var root = new BorderPane(output);
        root.setTop(top);
        root.setBottom(bottom);
        BorderPane.setMargin(output, new Insets(8, 0, 8, 0));
        root.setPadding(new Insets(10));
        setScene(new Scene(root, 700, 550));
    }

    private void send() {
        String prompt = input.getText().trim();
        if (prompt.isEmpty())
            return;
        input.clear();
        send.setDisable(true);
        lastPrompt = prompt;
        output.appendText("\n> " + prompt + "\n\n");
        if (backendChoice.getValue() == Backend.ANYTHINGLLM) {
            try {
                sendAnything(prompt);
            } catch (Exception ex) {
                output.appendText("[AnythingLLM] " + ex.getMessage() + "\n");
                send.setDisable(false);
            }
            return;
        }
        String full = includeContext.isSelected() ? buildContext() + "\nREQUEST\n" + prompt : prompt;
        final ImageJob job = attach.getValue().equals(ATTACH_NONE) ? null : captureImageJob(attach.getValue());
        if (!attach.getValue().equals(ATTACH_NONE) && job == null) {
            output.appendText("[no image or region to attach]\n");
            send.setDisable(false);
            return;
        }

        final java.nio.file.Path skillsDir = resolveSkillsDir(false);
        final String skills = skillsBlock(skillsDir, job != null);
        if (job != null && !hasSkill(skillsDir, PATHOLOGY_SKILL))
            output.appendText("[pathology skill not found - use 'Skills folder' to choose where it lives]\n");

        final Backend backend = backendChoice.getValue();
        if (backend != Backend.CLAUDE) {
            sendLocal(backend, full, job, skillsDir, prompt);
            return;
        }

        Thread t = new Thread(() -> {
            try {
                String text = full;
                if (job != null) {
                    var png = writeImage(job);
                    text += "\n\nATTACHED IMAGE (" + job.label() + ", downsample " + String.format("%.2f", job.downsample())
                            + "): " + png + "\nRead this image file.";
                    append("[attached " + job.label() + "]\n");
                }
                text += skills;
                runClaude(text, skillsDir);
            } catch (Exception ex) {
                append("\n[error] " + ex.getMessage() + "\n");
            } finally {
                Platform.runLater(() -> send.setDisable(false));
            }
        }, "claude-cli");
        t.setDaemon(true);
        t.start();
    }

    /** Gather a description of the live image for the prompt. */
    private String buildContext() {
        var sb = new StringBuilder("CONTEXT\n");
        var project = qupath.getProject();
        if (project != null)
            sb.append("Project: ").append(project.getName()).append(" (")
              .append(project.getImageList().size()).append(" images)\n");
        var imageData = qupath.getImageData();
        if (imageData == null)
            return sb.append("No image open.\n").toString();
        var server = imageData.getServer();
        var hier = imageData.getHierarchy();
        var cal = server.getPixelCalibration();
        sb.append("Image: ").append(server.getMetadata().getName())
          .append(", ").append(server.getWidth()).append("x").append(server.getHeight()).append(" px")
          .append(", type=").append(imageData.getImageType())
          .append(", channels=").append(server.nChannels())
          .append(", pixel size=").append(cal.hasPixelSizeMicrons()
                  ? cal.getAveragedPixelSizeMicrons() + " um" : "unknown").append("\n");

        var annotations = hier.getAnnotationObjects();
        var detections = hier.getDetectionObjects();
        sb.append("Annotations: ").append(annotations.size()).append(" ")
          .append(countByClass(annotations)).append("\n");
        sb.append("Detections: ").append(detections.size()).append(" ")
          .append(countByClass(detections)).append("\n");
        sb.append("Annotation measurements: ").append(measurementNames(annotations)).append("\n");
        sb.append("Detection measurements: ").append(measurementNames(detections)).append("\n");

        var selected = hier.getSelectionModel().getSelectedObjects();
        sb.append("Selected objects: ").append(selected.size()).append("\n");
        int shown = 0;
        for (var o : selected) {
            if (shown++ >= 5) {
                sb.append("  ...\n");
                break;
            }
            sb.append("  - ").append(o.getClass().getSimpleName())
              .append(" name=").append(o.getName())
              .append(" class=").append(o.getPathClass());
            var roi = o.getROI();
            if (roi != null)
                sb.append(" roi=").append(roi.getRoiName()).append(" bounds=[")
                  .append((int) roi.getBoundsX()).append(",").append((int) roi.getBoundsY()).append(",")
                  .append((int) roi.getBoundsWidth()).append("x").append((int) roi.getBoundsHeight()).append("]");
            sb.append(" children=").append(o.nChildObjects()).append("\n");
        }
        return sb.toString();
    }

    private static String countByClass(java.util.Collection<? extends qupath.lib.objects.PathObject> objs) {
        var counts = new java.util.TreeMap<String, Integer>();
        for (var o : objs)
            counts.merge(String.valueOf(o.getPathClass()), 1, Integer::sum);
        return counts.toString();
    }

    /** Measurement names from a sample of objects (capped to keep the prompt small). */
    private static String measurementNames(java.util.Collection<? extends qupath.lib.objects.PathObject> objs) {
        var names = new java.util.LinkedHashSet<String>();
        int n = 0;
        for (var o : objs) {
            names.addAll(o.getMeasurementList().getNames());
            if (++n >= 50)
                break;
        }
        var list = new ArrayList<>(names);
        if (list.size() > 60)
            return list.subList(0, 60) + " ... (" + list.size() + " total)";
        return list.toString();
    }

    private void runClaude(String prompt, java.nio.file.Path skillsDir) throws IOException, InterruptedException {
        String cmd = CLAUDE_CMD.get().trim();
        java.nio.file.Path promptFile = systemPromptFile();
        String model = modelChoice.getValue();
        String modelArgs = (model == null || model.isBlank() || model.equals(MODEL_DEFAULT))
                ? "" : " --model '" + model.replace("'", "'\\''") + "'";
        List<String> args = new ArrayList<>();
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        if (windows) {
            args.addAll(List.of("cmd", "/c", cmd, "-p", "--append-system-prompt-file", promptFile.toString(),
                    "--allowedTools", "Read,Glob,Grep", "--add-dir", TMP_DIR.toString()));
            if (!modelArgs.isEmpty())
                args.addAll(List.of("--model", model));
            if (skillsDir != null)
                args.addAll(List.of("--add-dir", skillsDir.toString()));
        } else {
            // GUI apps on macOS/Linux often lack the user's PATH; use the user's own login shell
            String shell = System.getenv("SHELL");
            if (shell == null || shell.isBlank())
                shell = "/bin/sh";
            args.addAll(List.of(shell, "-lc", cmd + " -p --append-system-prompt-file '" + promptFile + "'"
                    + " --allowedTools Read,Glob,Grep --add-dir " + shellQuote(TMP_DIR.toString()) + modelArgs
                    + (skillsDir == null ? "" : " --add-dir " + shellQuote(skillsDir.toString()))));
        }
        var pb = new ProcessBuilder(args).redirectErrorStream(true);
        if (!windows) {
            // Fallback for common install locations (native installer, Homebrew, npm)
            String home = System.getProperty("user.home");
            String extra = home + "/.local/bin:" + home + "/.claude/local:/opt/homebrew/bin:/usr/local/bin";
            String path = pb.environment().getOrDefault("PATH", "/usr/bin:/bin");
            pb.environment().put("PATH", extra + ":" + path);
        }
        var project = qupath.getProject();
        File dir = project != null && project.getPath() != null
                ? project.getPath().getParent().toFile()
                : new File(System.getProperty("user.home"));
        pb.directory(dir);
        Process p = pb.start();
        try (var os = p.getOutputStream()) {
            os.write(prompt.getBytes(StandardCharsets.UTF_8));
        }
        var response = new StringBuilder();
        try (var r = new java.io.BufferedReader(
                new java.io.InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                response.append(line).append('\n');
                append(line + "\n");
            }
        }
        int code = p.waitFor();
        if (code != 0)
            append("\n[claude exited with code " + code + "]\n");
        String r = response.toString();
        if (r.contains("Failed to authenticate") || r.contains("Not logged in") || r.contains("Invalid API key")
                || r.contains("/login"))
            append("[claude isn't logged in: run 'claude auth login' in a terminal, then restart QuPath - or switch Backend to a local model]\n");

        finishResponse(response.toString());
    }

    /** Remember the reply for export, and its last Groovy block for the script editor. */
    private void finishResponse(String response) {
        lastResponse = response;
        Platform.runLater(() -> exportMd.setDisable(false));

        Matcher m = GROOVY_BLOCK.matcher(response);
        String last = null;
        while (m.find())
            last = m.group(1);
        if (last != null) {
            var missing = ScriptImports.missing(last);
            var original = last;
            var fixed = ScriptImports.addImports(last, missing);
            lastScript = fixed;
            if (!missing.isEmpty()) {
                lastResponse = response.replace(original, fixed);
                // Correct the code shown in the chat too, so that copying it from there works
                Platform.runLater(() -> {
                    int at = output.getText().lastIndexOf(original);
                    if (at >= 0)
                        output.replaceText(at, at + original.length(), fixed);
                    output.appendText((at >= 0
                            ? "\n[Added missing imports to the script above:]\n"
                            : "\n[The script above is missing imports. \"Open last script in editor\" has them added:]\n")
                            + String.join("\n", missing) + "\n");
                });
            }
            Platform.runLater(() -> openScript.setDisable(false));
        }
    }

    private void updateModelLabel() {
        String v = modelChoice.getValue();
        var backend = backendChoice.getValue();
        if (backend == Backend.ANYTHINGLLM) {
            modelLabel.setText(anything == null ? "" : anything.modelDescription());
            return;
        }
        if (backend == null || backend == Backend.CLAUDE) {
            modelLabel.setText(v == null || v.isBlank() || v.equals(MODEL_DEFAULT)
                    ? "using the claude CLI's own default model" : "will run as: " + v);
            return;
        }
        if (v == null || v.isBlank()) {
            modelLabel.setText("no model selected - click \u21bb to load the models " + backend.label + " offers");
            return;
        }
        var info = localModels.get(v);
        String images = info == null || info.vision() == null ? ""
                : info.vision() ? " - reads images" : " - text only, can't read attached images";
        modelLabel.setText("runs locally: " + modelId(v) + " via " + serverUrl.getText() + images);
    }

    /** Write the most recent response to a timestamped .md file in the export folder. */
    private void exportMarkdown() {
        String response = lastResponse;
        if (response == null || response.isBlank()) {
            output.appendText("[nothing to export yet]\n");
            return;
        }
        try {
            var dir = java.nio.file.Path.of(EXPORT_DIR_PREF.get());
            java.nio.file.Files.createDirectories(dir);
            String stamp = java.time.LocalDateTime.now().format(FILE_STAMP);
            var file = dir.resolve("llm-assistant-" + stamp + ".md");

            var sb = new StringBuilder();
            sb.append("# QuPath LLM Assistant note\n\n");
            sb.append("- Date: ").append(java.time.LocalDateTime.now()).append("\n");
            sb.append("- Backend: ").append(backendChoice.getValue()).append("\n");
            sb.append("- Model: ").append(backendChoice.getValue() == Backend.ANYTHINGLLM
                    ? anything.modelDescription() : modelChoice.getValue()).append("\n");
            var imageData = qupath.getImageData();
            if (imageData != null)
                sb.append("- Image: ").append(imageData.getServer().getMetadata().getName()).append("\n");
            sb.append("- Research use only - not a validated diagnostic tool.\n\n");
            if (lastPrompt != null)
                sb.append("## Prompt\n\n").append(lastPrompt).append("\n\n");
            sb.append("## Response\n\n").append(response).append("\n");

            java.nio.file.Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
            output.appendText("[exported to " + file + "]\n");
        } catch (IOException ex) {
            output.appendText("[export failed] " + ex.getMessage() + "\n");
        }
    }

    private static final java.nio.file.Path TMP_DIR = createTmpDir();

    private static java.nio.file.Path createTmpDir() {
        try {
            var d = java.nio.file.Files.createTempDirectory("qupath-claude-");
            d.toFile().deleteOnExit();
            return d;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private record ImageJob(qupath.lib.images.servers.ImageServer<java.awt.image.BufferedImage> server,
                            int x, int y, int w, int h, double downsample, String label) {}

    /** Work out the region to export (must run on the FX thread). */
    private ImageJob captureImageJob(String mode) {
        var viewer = qupath.getViewer();
        var server = viewer == null ? null : viewer.getServer();
        if (server == null)
            return null;
        java.awt.Rectangle r;
        String label;
        if (mode.equals(ATTACH_SELECTION)) {
            var sel = viewer.getSelectedObject();
            if (sel == null || sel.getROI() == null)
                return null;
            var roi = sel.getROI();
            r = new java.awt.Rectangle((int) roi.getBoundsX(), (int) roi.getBoundsY(),
                    Math.max(1, (int) Math.ceil(roi.getBoundsWidth())), Math.max(1, (int) Math.ceil(roi.getBoundsHeight())));
            label = "selected region " + r.width + "x" + r.height + " px at (" + r.x + "," + r.y + ")";
        } else {
            r = viewer.getDisplayedRegionShape().getBounds();
            label = "viewport " + r.width + "x" + r.height + " px at (" + r.x + "," + r.y + ")";
        }
        r = r.intersection(new java.awt.Rectangle(0, 0, server.getWidth(), server.getHeight()));
        if (r.isEmpty())
            return null;
        double ds = Math.max(1.0, Math.max(r.width, r.height) / (double) MAX_IMAGE_SIDE);
        return new ImageJob(server, r.x, r.y, r.width, r.height, ds, label);
    }

    private static java.nio.file.Path writeImage(ImageJob j) throws IOException {
        var img = j.server().readRegion(j.downsample(), j.x(), j.y(), j.w(), j.h());
        var f = java.nio.file.Files.createTempFile(TMP_DIR, "region-", ".png");
        javax.imageio.ImageIO.write(img, "png", f.toFile());
        f.toFile().deleteOnExit();
        return f;
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    static boolean hasSkill(java.nio.file.Path root, String name) {
        return root != null && java.nio.file.Files.isRegularFile(root.resolve(name).resolve("SKILL.md"));
    }

    /**
     * The folder holding the skill folders: the saved preference if it still exists, else the Claude Code default
     * (~/.claude/skills) if the pathology skill is already there, else ask the user (only if {@code prompt}).
     */
    private java.nio.file.Path resolveSkillsDir(boolean prompt) {
        String saved = SKILLS_DIR_PREF.get();
        if (saved != null && !saved.isBlank() && java.nio.file.Files.isDirectory(java.nio.file.Path.of(saved)))
            return java.nio.file.Path.of(saved);
        var defaultDir = java.nio.file.Path.of(System.getProperty("user.home"), ".claude", "skills");
        if (hasSkill(defaultDir, PATHOLOGY_SKILL)) {
            SKILLS_DIR_PREF.set(defaultDir.toString());
            updateSkillsTooltip();
            return defaultDir;
        }
        return prompt ? chooseSkillsDir() : null;
    }

    /** Ask for the skills folder; create the pathology skill there from the template if it's missing. */
    private java.nio.file.Path chooseSkillsDir() {
        var chooser = new javafx.stage.DirectoryChooser();
        chooser.setTitle("Choose the folder that contains (or will contain) " + PATHOLOGY_SKILL + " and " + SCRIPTING_SKILL);
        var home = java.nio.file.Path.of(System.getProperty("user.home"));
        for (var c : List.of(SKILLS_DIR_PREF.get() == null ? "" : SKILLS_DIR_PREF.get(),
                home.resolve(".claude").resolve("skills").toString(), home.toString())) {
            if (!c.isBlank() && java.nio.file.Files.isDirectory(java.nio.file.Path.of(c))) {
                chooser.setInitialDirectory(new File(c));
                break;
            }
        }
        File picked = chooser.showDialog(this);
        if (picked == null)
            return null;
        var dir = picked.toPath();
        // Picking a skill folder itself (one with SKILL.md) means its parent is the skills folder
        if (java.nio.file.Files.isRegularFile(dir.resolve("SKILL.md")) && dir.getParent() != null)
            dir = dir.getParent();
        try {
            if (!hasSkill(dir, PATHOLOGY_SKILL)) {
                var skill = dir.resolve(PATHOLOGY_SKILL);
                java.nio.file.Files.createDirectories(skill.resolve("references"));
                java.nio.file.Files.createDirectories(skill.resolve("examples"));
                java.nio.file.Files.write(skill.resolve("SKILL.md"), readResource("skill-template.md"));
                output.appendText("[created " + skill + " from the template]\n");
            }
        } catch (IOException ex) {
            output.appendText("[could not create the pathology skill] " + ex.getMessage() + "\n");
        }
        SKILLS_DIR_PREF.set(dir.toString());
        updateSkillsTooltip();
        output.appendText("[skills folder: " + dir + (hasSkill(dir, SCRIPTING_SKILL) ? "" : " (no " + SCRIPTING_SKILL + " found)") + "]\n");
        return dir;
    }

    private void openSkillsFolder() {
        var dir = resolveSkillsDir(true);
        if (dir == null)
            return;
        // QuPath's helper handles macOS, Windows and Linux (java.awt.Desktop is often unsupported on Linux)
        if (!GuiTools.browseDirectory(dir.toFile()))
            output.appendText("[skills folder: " + dir + "]\n");
    }

    private void updateSkillsTooltip() {
        String saved = SKILLS_DIR_PREF.get();
        skillsFolder.setTooltip(new javafx.scene.control.Tooltip(saved == null || saved.isBlank()
                ? "Not set yet - click to choose the folder holding the skills"
                : "Skills: " + saved));
    }

    private static final String SKILLS_GUIDE_URL =
            "https://github.com/cpathunimol-cmyk/qupath-extension-claude/blob/main/SKILLS.md";
    private static final String SKILLS_GUIDE_SHORT = """

            [skills] A skill is a folder with a SKILL.md (instructions) plus optional references/ and examples/.
              - qupath-pathology/   image reviews. Add an organ: references/<organ>/INDEX.md (one line per card,
                                    plus a 'Keywords: ...' line) and its cards; example images in examples/<organ>/.
              - qupath-scripting/   code: SKILL.md + references/code/ (QuPath javadoc extract).
              - qupath-<anything>/  your own skill, e.g. qupath-ihc-scoring. Its SKILL.md starts with
                                    ---  name / description / keywords: ki67, mib1  ---
                Claude Code reads it when its description fits; local models get it pasted in when a keyword
                appears in the request, the image name or the project name.
            Use 'Create a new skill...' or 'Add an organ...' in this menu to start from a template.
            Full guide: %s
            """.formatted(SKILLS_GUIDE_URL);

    private String askText(String title, String header, String prompt) {
        var dialog = new javafx.scene.control.TextInputDialog();
        dialog.initOwner(this);
        dialog.setTitle(title);
        dialog.setHeaderText(header);
        dialog.setContentText(prompt);
        return dialog.showAndWait().map(String::strip).orElse("");
    }

    private static String slug(String s) {
        return s.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }

    /** Create qupath-<name>/SKILL.md (plus references/ and examples/) from a template, then open the folder. */
    private void createSkill() {
        var root = resolveSkillsDir(true);
        if (root == null)
            return;
        String name = slug(askText("Create a new skill", "Skill folders are named qupath-<name>, e.g. qupath-ihc-scoring.",
                "Name:").replaceFirst("(?i)^qupath-", ""));
        if (name.isEmpty())
            return;
        var dir = root.resolve("qupath-" + name);
        if (java.nio.file.Files.exists(dir.resolve("SKILL.md"))) {
            output.appendText("[" + dir + " already exists]\n");
            GuiTools.browseDirectory(dir.toFile());
            return;
        }
        String keywords = askText("Create a new skill", "Words that should switch this skill on for local models\n"
                + "(found in the request, image name or project name). Comma-separated.", "Keywords:");
        try {
            java.nio.file.Files.createDirectories(dir.resolve("references"));
            java.nio.file.Files.createDirectories(dir.resolve("examples"));
            String template = new String(readResource("extra-skill-template.md"), StandardCharsets.UTF_8)
                    .replace("{{name}}", "qupath-" + name)
                    .replace("{{keywords}}", keywords.isBlank() ? name.replace('-', ',') : keywords);
            java.nio.file.Files.writeString(dir.resolve("SKILL.md"), template);
            output.appendText("[created " + dir.resolve("SKILL.md") + " - edit its description and instructions]\n");
            GuiTools.browseDirectory(dir.toFile());
        } catch (IOException ex) {
            output.appendText("[could not create the skill] " + ex.getMessage() + "\n");
        }
    }

    /** Create qupath-pathology/references/<organ>/INDEX.md and examples/<organ>/ from a template. */
    private void createOrgan() {
        var root = resolveSkillsDir(true);
        if (root == null || !hasSkill(root, PATHOLOGY_SKILL))
            return;
        String organ = slug(askText("Add an organ", "Creates references/<organ>/ and examples/<organ>/ in the pathology skill.",
                "Organ (e.g. lung, thyroid):"));
        if (organ.isEmpty())
            return;
        var skill = root.resolve(PATHOLOGY_SKILL);
        var refs = skill.resolve("references").resolve(organ);
        try {
            java.nio.file.Files.createDirectories(refs);
            java.nio.file.Files.createDirectories(skill.resolve("examples").resolve(organ));
            if (!java.nio.file.Files.exists(refs.resolve("INDEX.md"))) {
                String keywords = askText("Add an organ", "Other words that point to this organ (any language),\n"
                        + "e.g. for lung: polmon, pulmonary, bronch, NSCLC. Comma-separated.", "Keywords:");
                java.nio.file.Files.writeString(refs.resolve("INDEX.md"), """
                        # %s - reference cards

                        Keywords: %s

                        One line per card: [Title](file.md) - key microscopic features
                          DDx: ... · IHC: ...

                        - [Example entity](example-entity.md) - feature 1, feature 2, feature 3
                          DDx: entity A, entity B · IHC: marker +ve
                        """.formatted(organ.substring(0, 1).toUpperCase() + organ.substring(1),
                        keywords.isBlank() ? organ : organ + ", " + keywords));
            }
            output.appendText("[organ folder ready: " + refs + " - add one .md card per entity and list it in INDEX.md;"
                    + " also add a line for it in references/INDEX.md]\n");
            GuiTools.browseDirectory(refs.toFile());
        } catch (IOException ex) {
            output.appendText("[could not create the organ folder] " + ex.getMessage() + "\n");
        }
    }

    /** A user skill folder named qupath-* (other than the two built-in ones), described by its SKILL.md frontmatter. */
    private record ExtraSkill(java.nio.file.Path dir, String name, String description, List<String> keywords) {
        /** True if a keyword (or, without keywords, a word of the folder name after "qupath-") occurs in {@code text}. */
        boolean matches(String text) {
            var words = keywords.isEmpty()
                    ? List.of(name.substring("qupath-".length()).split("-")) : keywords;
            return words.stream().map(w -> w.trim().toLowerCase()).anyMatch(w -> w.length() >= 3 && startsAWord(text, w));
        }
    }

    /** Skills the user added next to the built-in ones: folders named qupath-something with a SKILL.md. */
    private static List<ExtraSkill> extraSkills(java.nio.file.Path root) {
        var out = new ArrayList<ExtraSkill>();
        if (root == null || !java.nio.file.Files.isDirectory(root))
            return out;
        try (var dirs = java.nio.file.Files.list(root)) {
            for (var dir : dirs.sorted().toList()) {
                String name = dir.getFileName().toString();
                if (!name.startsWith("qupath-") || name.equals(PATHOLOGY_SKILL) || name.equals(SCRIPTING_SKILL)
                        || !java.nio.file.Files.isRegularFile(dir.resolve("SKILL.md")))
                    continue;
                var front = frontmatter(readSkillFile(dir.resolve("SKILL.md")));
                var keywords = new ArrayList<String>();
                for (var k : front.getOrDefault("keywords", "").replaceAll("[\\[\\]\"]", "").split(","))
                    if (!k.isBlank())
                        keywords.add(k.trim());
                out.add(new ExtraSkill(dir, name, front.getOrDefault("description", ""), keywords));
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    /** The simple key: value lines of a SKILL.md frontmatter block. */
    private static java.util.Map<String, String> frontmatter(String text) {
        var map = new java.util.HashMap<String, String>();
        var lines = text.lines().toList();
        if (lines.isEmpty() || !lines.get(0).strip().equals("---"))
            return map;
        for (int i = 1; i < lines.size() && !lines.get(i).strip().equals("---"); i++) {
            int c = lines.get(i).indexOf(':');
            if (c > 0)
                map.put(lines.get(i).substring(0, c).strip().toLowerCase(), lines.get(i).substring(c + 1).strip());
        }
        return map;
    }

    /**
     * Words pointing to each organ folder of the pathology skill's references/: the folder name, a "Keywords:" line in
     * its INDEX.md, and built-in synonyms for the bundled organs. New organ folders work without code changes.
     */
    static java.util.Map<String, List<String>> organWords(java.nio.file.Path references) {
        var map = new java.util.LinkedHashMap<String, List<String>>();
        if (!java.nio.file.Files.isDirectory(references))
            return map;
        try (var dirs = java.nio.file.Files.list(references)) {
            for (var dir : dirs.sorted().toList()) {
                if (!java.nio.file.Files.isRegularFile(dir.resolve("INDEX.md")))
                    continue;
                String organ = dir.getFileName().toString();
                var words = new ArrayList<String>();
                words.add(organ.toLowerCase().replace('-', ' '));
                words.addAll(ORGAN_WORDS.getOrDefault(organ, List.of()));
                readSkillFile(dir.resolve("INDEX.md")).lines()
                        .filter(l -> l.toLowerCase().startsWith("keywords:"))
                        .findFirst()
                        .ifPresent(l -> {
                            for (var k : l.substring(9).split(","))
                                if (k.strip().length() >= 3)
                                    words.add(k.strip().toLowerCase());
                        });
                map.put(organ, words);
            }
        } catch (IOException ignored) {
        }
        return map;
    }

    /** Point Claude at the skills by absolute path, so they work whether or not the CLI auto-discovers them. */
    private static String skillsBlock(java.nio.file.Path root, boolean imageAttached) {
        var sb = new StringBuilder();
        if (imageAttached && hasSkill(root, PATHOLOGY_SKILL))
            sb.append("\n- Image review: read ").append(root.resolve(PATHOLOGY_SKILL).resolve("SKILL.md"))
              .append(" first and follow it; its references/ and examples/ are next to it.");
        if (hasSkill(root, SCRIPTING_SKILL))
            sb.append("\n- QuPath code: if the request involves writing or fixing a script, read ")
              .append(root.resolve(SCRIPTING_SKILL).resolve("SKILL.md"))
              .append(" first and check every API call against its references/.");
        for (var extra : extraSkills(root))
            sb.append("\n- Extra skill ").append(extra.name()).append(": ")
              .append(extra.description().isBlank() ? "(no description)." : extra.description().replaceFirst("([^.])$", "$1."))
              .append(" If relevant, read ").append(extra.dir().resolve("SKILL.md")).append(".");
        return sb.length() == 0 ? "" : "\n\nSKILLS" + sb;
    }

    /**
     * Load a bundled resource. QuPath's extension class loader doesn't always resolve resources through
     * Class.getResourceAsStream, so fall back to other loaders and finally to reading the jar directly.
     */
    private static byte[] readResource(String name) throws IOException {
        String full = "qupath/ext/claude/" + name;
        var candidates = new java.util.ArrayList<java.util.function.Supplier<java.io.InputStream>>();
        candidates.add(() -> ClaudeStage.class.getResourceAsStream(name));
        candidates.add(() -> ClaudeStage.class.getClassLoader().getResourceAsStream(full));
        candidates.add(() -> Thread.currentThread().getContextClassLoader().getResourceAsStream(full));
        for (var c : candidates) {
            try (var in = c.get()) {
                if (in != null)
                    return in.readAllBytes();
            } catch (Exception ignored) {
            }
        }
        try {
            var loc = ClaudeStage.class.getProtectionDomain().getCodeSource().getLocation();
            try (var zip = new java.util.zip.ZipFile(new File(loc.toURI()))) {
                var entry = zip.getEntry(full);
                if (entry != null)
                    try (var in = zip.getInputStream(entry)) {
                        return in.readAllBytes();
                    }
            }
        } catch (Exception e) {
            throw new IOException("Could not load bundled resource " + name + ": " + e, e);
        }
        throw new IOException("Bundled resource not found: " + name);
    }

    private static java.nio.file.Path systemPromptFile() throws IOException {
        var f = java.nio.file.Files.createTempFile("qupath-claude-system", ".md");
        f.toFile().deleteOnExit();
        java.nio.file.Files.write(f, readResource("system-prompt.md"));
        return f;
    }

    // ---------------------------------------------------------------- local models (Ollama, colibri)

    private static javafx.beans.property.StringProperty urlPref(Backend b) {
        return b == Backend.COLIBRI ? COLIBRI_URL_PREF : OLLAMA_URL_PREF;
    }

    private static javafx.beans.property.StringProperty modelPref(Backend b) {
        return b == Backend.COLIBRI ? COLIBRI_MODEL_PREF : OLLAMA_MODEL_PREF;
    }

    /** The model id behind a label in the model list ("name  (vision)" -> "name"). */
    private static String modelId(String label) {
        if (label == null)
            return "";
        int i = label.indexOf("  (");
        return (i > 0 ? label.substring(0, i) : label).trim();
    }

    private void onBackendChanged(Backend b) {
        if (b == null)
            b = Backend.CLAUDE;
        BACKEND_PREF.set(b.name());
        boolean workspaceBackend = b == Backend.ANYTHINGLLM;
        boolean local = b == Backend.OLLAMA || b == Backend.COLIBRI;
        setVisibleManaged(claudePath, b == Backend.CLAUDE);
        setVisibleManaged(anything.row, workspaceBackend);
        setVisibleManaged(anything.sourcesPane, workspaceBackend);
        setVisibleManaged(modelChoice, !workspaceBackend);
        modelCaption.setVisible(!workspaceBackend);
        modelCaption.setManaged(!workspaceBackend);
        if (workspaceBackend && !attach.getItems().contains(ATTACH_SCREENSHOT))
            attach.getItems().add(ATTACH_SCREENSHOT);
        if (!workspaceBackend) {
            if (ATTACH_SCREENSHOT.equals(attach.getValue()))
                attach.setValue(ATTACH_NONE);
            attach.getItems().remove(ATTACH_SCREENSHOT);
        }
        setVisibleManaged(serverUrl, local);
        setVisibleManaged(refreshModels, local);
        setVisibleManaged(think, local);
        setVisibleManaged(colibriMenu, b == Backend.COLIBRI);
        switchingModels = true;
        try {
            if (local) {
                serverUrl.setText(urlPref(b).get());
                localModels.clear();
                String saved = modelPref(b).get();
                modelChoice.getItems().setAll(saved == null || saved.isBlank() ? List.of() : List.of(saved));
                modelChoice.setValue(saved == null || saved.isBlank() ? null : saved);
            } else if (b == Backend.CLAUDE) {
                modelChoice.getItems().setAll(MODEL_DEFAULT, "sonnet", "opus", "fable", "haiku");
                String saved = MODEL_PREF.get();
                modelChoice.setValue(saved == null || saved.isBlank() ? MODEL_DEFAULT : saved);
            }
        } finally {
            switchingModels = false;
        }
        input.setPromptText(workspaceBackend ? "Ask the workspace, e.g. 'describe the attached region'" : local
                ? "Ask the local model, e.g. 'describe the attached region' or 'write a script to count cells per class'"
                : "Ask Claude, e.g. 'write a script to count tumour cells per annotation'");
        updateModelLabel();
        if (local)
            refreshLocalModels();
        if (workspaceBackend)
            anything.refresh();
    }

    private static void setVisibleManaged(javafx.scene.Node n, boolean on) {
        n.setVisible(on);
        n.setManaged(on);
    }

    private void saveServerUrlAndRefresh() {
        var b = backendChoice.getValue();
        if (b != Backend.OLLAMA && b != Backend.COLIBRI)
            return;
        String url = LocalLlm.trimUrl(serverUrl.getText());
        if (url.isBlank() || url.equals(LocalLlm.trimUrl(urlPref(b).get())))
            return;
        urlPref(b).set(url);
        serverUrl.setText(url);
        refreshLocalModels();
    }

    /** Ask the local server which models it has and fill the model list (in the background). */
    private void refreshLocalModels() {
        final Backend b = backendChoice.getValue();
        if (b != Backend.OLLAMA && b != Backend.COLIBRI)
            return;
        final String url = urlPref(b).get();
        Thread t = new Thread(() -> {
            try {
                var models = b == Backend.OLLAMA ? LocalLlm.listOllama(url) : LocalLlm.listOpenAi(url);
                Platform.runLater(() -> {
                    if (backendChoice.getValue() != b)
                        return;
                    switchingModels = true;
                    try {
                        localModels.clear();
                        var labels = new ArrayList<String>();
                        for (var m : models) {
                            localModels.put(m.label(), m);
                            labels.add(m.label());
                        }
                        modelChoice.getItems().setAll(labels);
                        String saved = modelPref(b).get();
                        String pick = labels.stream().filter(l -> modelId(l).equals(saved)).findFirst()
                                .orElse(saved != null && !saved.isBlank() ? saved : labels.isEmpty() ? null : labels.get(0));
                        modelChoice.setValue(pick);
                        if (pick != null)
                            modelPref(b).set(modelId(pick));
                    } finally {
                        switchingModels = false;
                    }
                    updateModelLabel();
                    if (models.isEmpty())
                        output.appendText("[" + b + ": the server at " + url + " has no chat models"
                                + (b == Backend.OLLAMA ? " - pull one, e.g. 'ollama pull gemma3' (reads images)" : "") + "]\n");
                });
            } catch (Exception ex) {
                append("[" + b + " not reachable at " + url + " - " + notRunningHint(b) + "]\n");
            }
        }, "local-models");
        t.setDaemon(true);
        t.start();
    }

    private static String notRunningHint(Backend b) {
        return b == Backend.OLLAMA
                ? "start the Ollama app (or run 'ollama serve'), or fix the address"
                : "use colibri > Start server, or run 'c/coli start' in the colibri folder";
    }

    /** Send the request to Ollama or colibri. Local models can't open files, so skills are pasted into the prompt. */
    private void sendLocal(Backend b, String full, ImageJob job, java.nio.file.Path skillsDir, String userPrompt) {
        final String url = urlPref(b).get();
        final String model = modelId(modelChoice.getValue());
        final var info = localModels.get(modelChoice.getValue() == null ? "" : modelChoice.getValue());
        if (model.isBlank() && b == Backend.OLLAMA) {
            output.appendText("[choose a model first - click ↻ to load the models Ollama offers]\n");
            send.setDisable(false);
            return;
        }
        final boolean wantsCode = CODE_REQUEST.matcher(userPrompt).find();
        final String imageName = qupath.getImageData() == null ? "" : qupath.getImageData().getServer().getMetadata().getName();
        final String projectName = qupath.getProject() == null ? "" : qupath.getProject().getName();

        Thread t = new Thread(() -> {
            try {
                if (b == Backend.COLIBRI && !LocalLlm.isUp(url, false))
                    startColibriAndWait();
                String chosenModel = model;
                if (chosenModel.isBlank()) {
                    var served = LocalLlm.listOpenAi(url);
                    chosenModel = served.isEmpty() ? "colibri" : served.get(0).id();
                }

                byte[] png = null;
                String text = full;
                if (job != null) {
                    if (info != null && Boolean.FALSE.equals(info.vision())) {
                        append("[" + chosenModel + " can't read images - sending the text only. Pick a model marked (vision).]\n");
                    } else {
                        png = java.nio.file.Files.readAllBytes(writeImage(job));
                        text += "\n\nATTACHED IMAGE: " + job.label() + ", downsample " + String.format("%.2f", job.downsample())
                                + ". The image is attached to this message.";
                        append("[attached " + job.label() + "]\n");
                    }
                }
                String skillText = localSkillText(skillsDir, png != null, wantsCode,
                        (userPrompt + " " + imageName + " " + projectName).toLowerCase(),
                        b == Backend.COLIBRI ? userPrompt : null);
                if (!skillText.isEmpty())
                    text += "\n\nSKILL TEXT (included for you; you cannot open files, so don't claim to read any path)\n" + skillText;
                String system = new String(readResource("system-prompt.md"), StandardCharsets.UTF_8)
                        + "\n\n# Running locally\nYou are a local model without tools or file access. Skills are pasted under"
                        + " SKILL TEXT in the request instead of a SKILLS block; follow them. If no SKILL TEXT is present"
                        + " for an image review, say the pathology skill wasn't found. Be concise.";

                append("[" + b + " · " + chosenModel + "]\n");
                long t0 = System.nanoTime();
                boolean thinking = think.isSelected();
                String response = b == Backend.OLLAMA
                        ? LocalLlm.chatOllama(url, chosenModel, system, text, png,
                                info != null && Boolean.TRUE.equals(info.thinking()) ? thinking : null, this::append, this::append)
                        : LocalLlm.chatOpenAi(url, chosenModel, system, text, png, thinking, this::append, this::append);
                append(String.format("%n[done in %.1f s]%n", (System.nanoTime() - t0) / 1e9));
                finishResponse(response);
            } catch (Exception ex) {
                append("\n[error] " + ex.getMessage() + "\n");
                if (ex.getMessage() != null && ex.getMessage().contains("can't reach"))
                    append("[" + notRunningHint(b) + "]\n");
            } finally {
                Platform.runLater(() -> send.setDisable(false));
            }
        }, "local-llm");
        t.setDaemon(true);
        t.start();
    }

    static String readSkillFile(java.nio.file.Path f) {
        try {
            return java.nio.file.Files.isRegularFile(f) ? java.nio.file.Files.readString(f) : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** Extra words (Italian/English stems) for the organ folders the bundled skill ships with. */
    private static final java.util.Map<String, List<String>> ORGAN_WORDS = java.util.Map.of(
            "skin", List.of("skin", "cutane", "cutis", "derm", "epiderm", "melan", "nevus", "nevi", "naev", "keratos",
                    "basal cell", "squamous cell"),
            "breast", List.of("breast", "mammar", "mammell", "seno", "ductal", "lobular", "dcis"),
            "colon", List.of("colon", "colorect", "colorett", "rectum", "rettal", "intestin", "bowel", "adenoma", "polyp"),
            "prostate", List.of("prostat", "gleason", "acinar"));

    /**
     * True if {@code word} occurs in {@code text} at the start of a word, so "nevus" matches "nevus" and "nevi_01" but
     * stems can't match inside other words ("acute" no longer matches "cute", "correct" no longer matches "rect").
     */
    static boolean startsAWord(String text, String word) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(word.toLowerCase()),
                Pattern.UNICODE_CHARACTER_CLASS).matcher(text.toLowerCase()).find();
    }

    /**
     * The skill text a local model needs, since it can't read files: the pathology skill (with the card index for the
     * organ the request or image name points to) for image reviews, and the scripting skill plus the QP/QPEx method
     * signatures for code requests. With {@code leanFor} set (colibri, where a CPU reads the prompt at a few tokens a
     * second) only the common methods and those whose names match words of that request are listed.
     */
    static String localSkillText(java.nio.file.Path root, boolean image, boolean code, String hints, String leanFor) {
        var sb = new StringBuilder();
        if (image && hasSkill(root, PATHOLOGY_SKILL)) {
            var skill = root.resolve(PATHOLOGY_SKILL);
            sb.append("## ").append(PATHOLOGY_SKILL).append("/SKILL.md\n").append(readSkillFile(skill.resolve("SKILL.md")));
            var organs = new ArrayList<String>();
            organWords(skill.resolve("references")).forEach((organ, words) -> {
                if (words.stream().anyMatch(w -> startsAWord(hints, w)))
                    organs.add(organ);
            });
            if (organs.isEmpty() || organs.size() > 2) {
                sb.append("\n\n## references/INDEX.md\n").append(readSkillFile(skill.resolve("references").resolve("INDEX.md")));
            } else {
                for (var organ : organs)
                    sb.append("\n\n## references/").append(organ).append("/INDEX.md\n")
                      .append(readSkillFile(skill.resolve("references").resolve(organ).resolve("INDEX.md")));
            }
        }
        if (code && hasSkill(root, SCRIPTING_SKILL)) {
            var skill = root.resolve(SCRIPTING_SKILL);
            if (sb.length() > 0)
                sb.append("\n\n");
            sb.append("## ").append(SCRIPTING_SKILL).append("/SKILL.md\n").append(readSkillFile(skill.resolve("SKILL.md")));
            var classes = skill.resolve("references").resolve("code").resolve("classes");
            for (var cls : List.of("QP", "QPEx")) {
                var methods = readSkillFile(classes.resolve(cls + ".md")).lines()
                        .filter(l -> l.startsWith("### `public static") && l.contains("("))
                        .map(l -> l.replaceFirst("^### `public static (final )?", "").replaceAll("`$", ""))
                        .filter(sig -> leanFor == null || isRelevant(sig, leanFor))
                        .distinct()
                        .collect(java.util.stream.Collectors.joining("\n"));
                if (!methods.isEmpty())
                    sb.append("\n\n## ").append(leanFor == null ? "Every" : "Common and matching").append(" static method of ").append(cls)
                      .append(" (QuPath 0.7; use only these, or say you are unsure)\n").append(methods);
            }
        }
        for (var extra : extraSkills(root)) {
            if (!extra.matches(hints))
                continue;
            String text = readSkillFile(extra.dir().resolve("SKILL.md"));
            if (text.length() > 8000)
                text = text.substring(0, 8000) + "\n[... truncated]";
            if (sb.length() > 0)
                sb.append("\n\n");
            sb.append("## ").append(extra.name()).append("/SKILL.md\n").append(text);
        }
        return sb.toString();
    }

    /** QP/QPEx methods most scripts need; listed even in a lean prompt. */
    private static final java.util.Set<String> CORE_METHODS = java.util.Set.of(
            "getCurrentImageData", "getCurrentHierarchy", "getCurrentServer", "getProject", "getAnnotationObjects",
            "getDetectionObjects", "getCellObjects", "getTileObjects", "getAllObjects", "getSelectedObjects",
            "getSelectedObject", "getPathClass", "fireHierarchyUpdate", "addObject", "addObjects", "removeObjects",
            "selectObjects", "selectAnnotations", "selectDetections", "runPlugin", "setImageType",
            "setColorDeconvolutionStains", "classifyDetectionsByCentroid", "runObjectClassifier", "print", "buildFilePath",
            "mkdirs", "createAnnotationsFromPixelClassifier", "getCurrentImageName", "resetSelection");
    private static final java.util.Set<String> STOP_WORDS = java.util.Set.of(
            "write", "script", "groovy", "with", "from", "that", "this", "have", "each", "make", "please", "using",
            "scrivi", "uno", "della", "delle", "nella", "nelle", "come", "ogni", "image", "qupath");

    private static boolean isRelevant(String signature, String request) {
        var m = Pattern.compile("(\\w+)\\(").matcher(signature);
        if (!m.find())
            return false;
        String name = m.group(1);
        if (CORE_METHODS.contains(name))
            return true;
        String lower = name.toLowerCase();
        for (var word : request.toLowerCase().split("[^a-z]+")) {
            if (word.length() < 4 || STOP_WORDS.contains(word))
                continue;
            if (lower.contains(word.substring(0, Math.min(word.length(), 5))))
                return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- AnythingLLM

    private AnythingPanel.Host anythingHost() {
        return new AnythingPanel.Host() {
            @Override
            public java.util.Map<String, List<String>> organWords() {
                var dir = resolveSkillsDir(false);
                return dir == null ? java.util.Map.of()
                        : ClaudeStage.organWords(dir.resolve(PATHOLOGY_SKILL).resolve("references"));
            }

            @Override
            public String metadataOrgan() {
                return ClaudeStage.this.metadataOrgan();
            }

            @Override
            public String imageAndProjectName() {
                var imageData = qupath.getImageData();
                String image = imageData == null ? "" : imageData.getServer().getMetadata().getName();
                return image + " " + (qupath.getProject() == null ? "" : qupath.getProject().getName());
            }

            @Override
            public java.nio.file.Path skillsDir() {
                return resolveSkillsDir(false);
            }
        };
    }

    /** An "organ" (or "tissue") value in the project entry's metadata or the image's properties. */
    private String metadataOrgan() {
        var imageData = qupath.getImageData();
        if (imageData == null)
            return null;
        var project = qupath.getProject();
        var entry = project == null ? null : project.getEntry(imageData);
        for (var key : List.of("organ", "organo", "tissue")) {
            if (entry != null)
                for (var e : entry.getMetadataMap().entrySet())
                    if (e.getKey().equalsIgnoreCase(key) && !e.getValue().isBlank())
                        return e.getValue();
            if (imageData.getProperty(key) instanceof String s && !s.isBlank())
                return s;
        }
        return null;
    }

    private void sendAnything(String prompt) {
        var host = anythingHost();
        boolean code = SCRIPT_REQUEST.matcher(prompt).find();
        var context = includeContext.isSelected() ? CaseContext.of(qupath.getImageData()) : null;
        String mode = attach.getValue();
        java.util.concurrent.Callable<byte[]> image = null;
        String note = "";
        if (mode.equals(ATTACH_SCREENSHOT)) {
            var viewer = qupath.getViewer();
            if (viewer != null && viewer.hasServer()) {
                var shot = GuiTools.makeViewerSnapshot(viewer);
                image = () -> png(shot);
                note = "The attached image is a screenshot of the viewer, with any visible object outlines.";
            }
        } else if (!mode.equals(ATTACH_NONE)) {
            var job = captureImageJob(mode);
            if (job != null) {
                image = () -> java.nio.file.Files.readAllBytes(writeImage(job));
                var selected = qupath.getViewer().getSelectedObject();
                String id = context == null || selected == null ? null : context.ids().get(selected);
                note = mode.equals(ATTACH_SELECTION)
                        ? "The attached image is the bounding box of " + (id == null ? "the selected object" : "[" + id + "]") + "."
                        : "The attached image is the region currently in the viewer.";
                note += String.format(" Downsample %.2f.", job.downsample());
            }
        }
        if (!mode.equals(ATTACH_NONE) && image == null) {
            output.appendText("[no image or region to attach]\n");
            send.setDisable(false);
            return;
        }
        var skillsDir = host.skillsDir();
        String scripting = code ? localSkillText(skillsDir, false, true, "", null) : "";
        var request = new AnythingPanel.Request(prompt, context == null ? "" : context.text(), note, image, code,
                scripting, anything.manualOrgan(), host.metadataOrgan(), prompt + " " + host.imageAndProjectName(),
                host.organWords(), skillsDir);
        anything.send(request, () -> send.setDisable(false), this::finishResponse);
    }

    /** PNG bytes, scaled down like attached regions if the screen is very large. */
    private static byte[] png(java.awt.image.BufferedImage img) throws IOException {
        double scale = Math.min(1.0, MAX_IMAGE_SIDE / (double) Math.max(img.getWidth(), img.getHeight()));
        if (scale < 1) {
            var small = new java.awt.image.BufferedImage((int) (img.getWidth() * scale), (int) (img.getHeight() * scale),
                    java.awt.image.BufferedImage.TYPE_INT_RGB);
            var g = small.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, small.getWidth(), small.getHeight(), null);
            g.dispose();
            img = small;
        }
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- colibri

    private java.nio.file.Path colibriDir() {
        String saved = COLIBRI_DIR_PREF.get();
        if (saved != null && !saved.isBlank() && Colibri.launcher(java.nio.file.Path.of(saved)) != null)
            return java.nio.file.Path.of(saved);
        var dir = Colibri.defaultDir();
        if (dir != null)
            COLIBRI_DIR_PREF.set(dir.toString());
        return dir;
    }

    private void buildColibriMenu() {
        var start = new javafx.scene.control.MenuItem("Start server");
        start.setOnAction(e -> runInBackground("colibri-start", this::startColibriAndWait));
        var stop = new javafx.scene.control.MenuItem("Stop server");
        stop.setOnAction(e -> runInBackground("colibri-stop", () -> {
            Colibri.stop(colibriDir(), this::append);
            append("[colibri stopped]\n");
        }));
        var fromOllama = new javafx.scene.control.MenuItem("Run an Ollama model with colibri...");
        fromOllama.setOnAction(e -> runInBackground("colibri-import", this::importOllamaModel));
        var useSetup = new javafx.scene.control.MenuItem("Use the model colibri's setup installed");
        useSetup.setOnAction(e -> {
            COLIBRI_MODEL_DIR_PREF.set("");
            output.appendText("[colibri will serve the model its own setup configured - restart the server to switch]\n");
        });
        var folder = new javafx.scene.control.MenuItem("Set colibri folder...");
        folder.setOnAction(e -> {
            var chooser = new javafx.stage.DirectoryChooser();
            chooser.setTitle("Choose the colibri folder (the one with c/coli)");
            File picked = chooser.showDialog(this);
            if (picked == null)
                return;
            if (Colibri.launcher(picked.toPath()) == null) {
                output.appendText("[no c/coli in " + picked + " - pick the folder colibri was cloned into]\n");
                return;
            }
            COLIBRI_DIR_PREF.set(picked.toString());
            output.appendText("[colibri folder: " + picked + "]\n");
        });
        var help = new javafx.scene.control.MenuItem("How to install colibri");
        help.setOnAction(e -> output.appendText("""

                [colibri] runs large mixture-of-experts models on modest machines: hot experts on the GPU, warm ones in
                RAM, cold ones on disk. Install (macOS/Linux):
                    git clone https://github.com/JustVugg/colibri ~/colibri
                    cd ~/colibri && ./start-here.sh
                The setup checks the machine, recommends a model that fits, builds the engine and downloads the model.
                Windows: run START-HERE.bat. Then choose 'colibri (local)' here; the server address is
                http://127.0.0.1:8000. To reuse a model Ollama already downloaded, use 'Run an Ollama model with colibri'.
                """));
        colibriMenu.getItems().setAll(start, stop, new javafx.scene.control.SeparatorMenuItem(), fromOllama, useSetup,
                new javafx.scene.control.SeparatorMenuItem(), folder, help);
        colibriMenu.setTooltip(new javafx.scene.control.Tooltip("Start/stop the colibri server, or serve an Ollama model with it"));
    }

    private interface IoTask {
        void run() throws Exception;
    }

    private void runInBackground(String name, IoTask task) {
        Thread t = new Thread(() -> {
            try {
                task.run();
            } catch (Exception ex) {
                append("[colibri] " + ex.getMessage() + "\n");
            }
        }, name);
        t.setDaemon(true);
        t.start();
    }

    private static int portOf(String url) {
        try {
            int port = URI.create(LocalLlm.trimUrl(url)).getPort();
            return port > 0 ? port : 8000;
        } catch (Exception e) {
            return 8000;
        }
    }

    /** Start colibri if it isn't answering, then wait until the model is loaded (large models take minutes). */
    private void startColibriAndWait() throws Exception {
        String url = COLIBRI_URL_PREF.get();
        if (LocalLlm.isUp(url, false)) {
            append("[colibri is already running at " + url + "]\n");
            Platform.runLater(this::refreshLocalModels);
            return;
        }
        var dir = colibriDir();
        if (dir == null)
            throw new IOException("colibri not found - use colibri > Set colibri folder..., or see 'How to install colibri'");
        String modelDir = COLIBRI_MODEL_DIR_PREF.get();
        var model = modelDir == null || modelDir.isBlank() ? null : java.nio.file.Path.of(modelDir);
        append("[starting colibri" + (model == null ? " with its configured model" : " with " + model) + " - loading can take a few minutes]\n");
        Colibri.start(dir, model, portOf(url), this::append);
        long deadline = System.currentTimeMillis() + 20 * 60_000L;
        while (!LocalLlm.isUp(url, false)) {
            if (model != null && !Colibri.managedServerRunning())
                throw new IOException("the colibri server stopped while loading - see the [colibri] lines above");
            if (System.currentTimeMillis() > deadline)
                throw new IOException("colibri didn't answer at " + url + " within 20 minutes; check 'c/coli logs -n 50'");
            Thread.sleep(2000);
        }
        append("[colibri ready at " + url + "]\n");
        Platform.runLater(this::refreshLocalModels);
    }

    /**
     * Let colibri serve a model Ollama already downloaded: pick it, link Ollama's GGUF blob, run coli import, and
     * restart the server with it. Only GGUF files of the architectures colibri supports can be used.
     */
    private void importOllamaModel() throws Exception {
        var dir = colibriDir();
        if (dir == null)
            throw new IOException("colibri not found - use colibri > Set colibri folder..., or see 'How to install colibri'");
        String ollamaUrl = OLLAMA_URL_PREF.get();
        List<LocalLlm.ModelInfo> models;
        try {
            models = LocalLlm.listOllama(ollamaUrl);
        } catch (Exception e) {
            throw new IOException("Ollama isn't reachable at " + ollamaUrl + " - start it to list its models");
        }
        var usable = new java.util.LinkedHashMap<String, java.nio.file.Path>();
        var refused = new ArrayList<String>();
        for (var m : models) {
            var show = LocalLlm.showOllama(ollamaUrl, m.id());
            String arch = show.has("model_info") && show.getAsJsonObject("model_info").has("general.architecture")
                    ? show.getAsJsonObject("model_info").get("general.architecture").getAsString() : "";
            String format = show.has("details") && show.getAsJsonObject("details").has("format")
                    ? show.getAsJsonObject("details").get("format").getAsString() : "";
            java.nio.file.Path blob = null;
            if (show.has("modelfile"))
                for (var line : show.get("modelfile").getAsString().lines().toList())
                    if (line.startsWith("FROM ") && line.contains("sha256-")) {
                        blob = java.nio.file.Path.of(line.substring(5).trim());
                        break;
                    }
            if (!"gguf".equals(format) || blob == null || !java.nio.file.Files.isRegularFile(blob))
                refused.add(m.id() + " (" + (format.isBlank() ? "no local GGUF file" : format + ", not a GGUF file") + ")");
            else if (!Colibri.SUPPORTED_ARCHITECTURES.contains(arch))
                refused.add(m.id() + " (architecture " + arch + " isn't supported by colibri)");
            else
                usable.put(m.id(), blob);
        }
        if (!refused.isEmpty())
            append("[colibri can't use: " + String.join("; ", refused) + "]\n");
        if (usable.isEmpty()) {
            append("[none of your Ollama models can run on colibri. It runs MoE families such as Qwen3/3.5/3.6, Qwen3-Coder,"
                    + " DeepSeek V4, GLM-5, MiMo and Kimi; e.g. 'ollama pull qwen3.6:35b', or install a model with colibri's setup]\n");
            return;
        }
        var choice = new java.util.concurrent.CompletableFuture<String>();
        Platform.runLater(() -> {
            var dialog = new javafx.scene.control.ChoiceDialog<>(usable.keySet().iterator().next(), usable.keySet());
            dialog.initOwner(this);
            dialog.setTitle("Run an Ollama model with colibri");
            dialog.setHeaderText("colibri reads Ollama's file in place (no copy) and keeps hot experts on the GPU,\n"
                    + "warm ones in RAM and cold ones on disk.");
            dialog.setContentText("Model:");
            choice.complete(dialog.showAndWait().orElse(null));
        });
        String picked = choice.get();
        if (picked == null)
            return;
        var imports = java.nio.file.Path.of(System.getProperty("user.home"), "colibri-models", "from-ollama");
        var modelDir = Colibri.importGguf(dir, usable.get(picked), picked, imports, this::append);
        COLIBRI_MODEL_DIR_PREF.set(modelDir.toString());
        append("[imported " + picked + " to " + modelDir + " - restarting colibri with it]\n");
        Colibri.stop(dir, this::append);
        startColibriAndWait();
    }

    private void openInEditor() {
        if (lastScript == null)
            return;
        ScriptEditor editor = qupath.getScriptEditor();
        if (editor != null)
            editor.showScript("LLM Assistant script", lastScript);
    }

    private void appendNow(String s) {
        output.appendText(s);
    }

    private void append(String s) {
        Platform.runLater(() -> output.appendText(s));
    }
}
