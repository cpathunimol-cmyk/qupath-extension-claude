package qupath.ext.claude;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.StringProperty;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import qupath.lib.gui.prefs.PathPrefs;

/** The AnythingLLM backend's part of the window: organ and workspace, settings, sources, and sending. */
final class AnythingPanel {

    /** What the panel needs to know about the open image and the skills. All methods are called on the FX thread. */
    interface Host {
        /** Words pointing to each organ folder of the pathology skill. */
        Map<String, List<String>> organWords();
        String metadataOrgan();
        String imageAndProjectName();
        Path skillsDir();
    }

    /**
     * One question, captured on the FX thread when Send is pressed.
     *
     * @param image     reads the PNG to attach (off the FX thread), or null
     * @param scripting the scripting skill and method signatures for a code request, else empty
     */
    record Request(String question, String context, String imageNote, Callable<byte[]> image, boolean code,
                   String scripting, String manualOrgan, String metadataOrgan, String nameHints,
                   Map<String, List<String>> organWords, Path skillsDir) {}

    private static final String AUTO = "Auto";

    private static final String CASE_INSTRUCTIONS = """
            INSTRUCTIONS
            - Facts about this case: cite the object ID, e.g. [A1]. Only the QUPATH CONTEXT and the attached image are
              about this case.
            - Guideline or literature claims: cite the retrieved passage as [CONTEXT n]. Passages and their figures
              describe other cases, never this one.
            - If neither supports a statement, write "not supported by the data".
            - Reply with: **Description** (only what is in the image and QUPATH CONTEXT) -> **Differential (ranked,
              with confidence)** -> **Evidence used** -> **What would change my mind** -> **Limitations / suggested
              stains or sampling**.""";

    private static final StringProperty URL_PREF =
            PathPrefs.createPersistentPreference("ext.claude.anythingllm.url", "http://127.0.0.1:3001");
    private static final StringProperty KEY_PREF =
            PathPrefs.createPersistentPreference("ext.claude.anythingllm.apiKey", "");
    private static final BooleanProperty REMOTE_PREF =
            PathPrefs.createPersistentPreference("ext.claude.anythingllm.allowRemote", false);
    private static final StringProperty MAP_PREF =
            PathPrefs.createPersistentPreference("ext.claude.anythingllm.workspaces", "{}");
    private static final StringProperty DEFAULT_PREF =
            PathPrefs.createPersistentPreference("ext.claude.anythingllm.defaultWorkspace", "");
    private static final BooleanProperty FALLBACK_PREF =
            PathPrefs.createPersistentPreference("ext.claude.anythingllm.cardFallback", true);
    private static final StringProperty MIN_SCORE_PREF =
            PathPrefs.createPersistentPreference("ext.claude.anythingllm.minScore", "0.30");

    private final Host host;
    private final Consumer<String> output;
    private final Window owner;
    private final ComboBox<String> organ = new ComboBox<>();
    private final Label workspaceLabel = new Label();
    final HBox row;
    private final TextArea sourcesArea = new TextArea();
    final TitledPane sourcesPane = new TitledPane("Retrieved sources", sourcesArea);

    private volatile List<AnythingLlm.Workspace> workspaces = List.of();
    private final Map<String, AnythingLlm.WorkspaceInfo> details = new ConcurrentHashMap<>();
    private final Map<String, String> pending = new ConcurrentHashMap<>();
    private Map<String, List<String>> words = Map.of();
    private String typed = "";
    /** Workspace the user picked when asked; kept until the image or the organ selection changes. */
    private String picked;
    /** The organ {@link #picked} was chosen for: a request about another organ asks again. */
    private String pickedFor;
    private Runnable onWorkspaceModel = () -> {};

    AnythingPanel(Window owner, Host host, Consumer<String> output) {
        this.owner = owner;
        this.host = host;
        this.output = output;
        organ.getItems().add(AUTO);
        organ.setValue(AUTO);
        organ.valueProperty().addListener((obs, was, now) -> {
            picked = null;
            updateLabel();
        });
        var settings = new Button("AnythingLLM settings...");
        settings.setOnAction(e -> showSettings());
        row = new HBox(8, new Label("Organ:"), organ, workspaceLabel, settings);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        sourcesArea.setEditable(false);
        sourcesArea.setWrapText(true);
        sourcesArea.setPrefRowCount(7);
        sourcesPane.setExpanded(false);
    }

    void setOnWorkspaceModel(Runnable r) {
        onWorkspaceModel = r;
    }

    /** The organ picked by hand, or null for automatic. */
    String manualOrgan() {
        String v = organ.getValue();
        return v == null || v.equals(AUTO) ? null : v;
    }

    /** The model of the workspace that would be used, as far as it is known. */
    String modelDescription() {
        var choice = resolveCurrent();
        var info = choice.slug() == null ? null : details.get(choice.slug());
        if (info == null)
            return "the model is set by the workspace";
        return "model set by the workspace: " + (info.model().isBlank() ? "AnythingLLM's system default" : info.model());
    }

    void imageChanged() {
        picked = null;
        organ.setValue(AUTO);
        refreshOrgans();
    }

    void typed(String text) {
        typed = text == null ? "" : text;
        updateLabel();
    }

    /** Re-read the organs and ask the server for its workspaces (in the background). */
    void refresh() {
        refreshOrgans();
        AnythingLlm client;
        try {
            client = client();
        } catch (IOException e) {
            output.accept("[AnythingLLM] " + e.getMessage() + "\n");
            return;
        }
        background(() -> {
            var list = client.workspaces();
            Platform.runLater(() -> {
                workspaces = list;
                saveMapping(Organs.autoFill(mapping(), list));
                details.clear();
                refreshOrgans();
            });
        }, null);
    }

    private static AnythingLlm client() throws IOException {
        return new AnythingLlm(URL_PREF.get(), KEY_PREF.get(), REMOTE_PREF.get());
    }

    private static Map<String, String> mapping() {
        return Organs.parseMapping(MAP_PREF.get());
    }

    private static void saveMapping(Map<String, String> m) {
        MAP_PREF.set(Organs.toJson(m));
    }

    /** Skill organ folders plus every organ in the mapping table, each with the words that name it. */
    private Map<String, List<String>> allWords(Map<String, List<String>> skillWords) {
        var out = new LinkedHashMap<>(skillWords);
        for (var name : mapping().keySet())
            out.putIfAbsent(name, List.of(name.replace('-', ' ')));
        return out;
    }

    private void refreshOrgans() {
        words = allWords(host.organWords());
        var items = new LinkedHashSet<String>();
        items.add(AUTO);
        items.addAll(words.keySet().stream().sorted().toList());
        String current = organ.getValue();
        if (!organ.getItems().equals(new ArrayList<>(items))) {
            organ.getItems().setAll(items);
            organ.setValue(items.contains(current) ? current : AUTO);
        }
        updateLabel();
    }

    private Organs.Choice resolveCurrent() {
        var choice = Organs.resolve(manualOrgan(), host.metadataOrgan(),
                typed + " " + host.imageAndProjectName(), words, mapping());
        return reusable(choice) ? new Organs.Choice(choice.organ(), picked, "picked by you") : choice;
    }

    private void updateLabel() {
        var choice = resolveCurrent();
        workspaceLabel.setText(choice.slug() == null
                ? "Workspace: you'll be asked (" + choice.reason() + ")"
                : "Workspace: " + name(choice.slug()) + " (" + (choice.organ() == null ? "" : choice.organ() + ", ")
                        + choice.reason() + ")");
        if (choice.slug() != null && !details.containsKey(choice.slug()) && !workspaces.isEmpty())
            fetchDetails(choice.slug());
        onWorkspaceModel.run();
    }

    private void fetchDetails(String slug) {
        if (pending.putIfAbsent(slug, slug) != null)
            return;
        background(() -> {
            try {
                var info = client().workspace(slug);
                Platform.runLater(() -> {
                    details.put(slug, info);
                    onWorkspaceModel.run();
                });
            } finally {
                pending.remove(slug);
            }
        }, null);
    }

    private String name(String slug) {
        return workspaces.stream().filter(w -> w.slug().equals(slug)).map(AnythingLlm.Workspace::name)
                .findFirst().orElse(slug);
    }

    /** Send a request; {@code done} runs when it ends, {@code finished} receives the answer for export. */
    void send(Request r, Runnable done, Consumer<String> finished) {
        sourcesArea.clear();
        sourcesPane.setText("Retrieved sources");
        double minScore = minScore();
        boolean fallback = FALLBACK_PREF.get();
        background(() -> {
            var client = client();
            var list = client.workspaces();
            var choice = onFx(() -> {
                workspaces = list;
                saveMapping(Organs.autoFill(mapping(), list));
                return chooseWorkspace(r);
            });
            if (choice == null) {
                print("[not sent: no workspace chosen]\n");
                return;
            }
            var info = client.workspace(choice.slug());
            details.put(choice.slug(), info);
            print("[AnythingLLM workspace: " + name(choice.slug()) + " · "
                    + (info.model().isBlank() ? "system default model" : info.model()) + " · "
                    + (choice.organ() == null ? "" : choice.organ() + ", ") + choice.reason() + "]\n");

            byte[] png = r.image() == null ? null : r.image().call();
            var message = new StringBuilder(r.question());
            if (!r.context().isEmpty())
                message.append("\n\n").append(r.context());
            if (png != null && !r.imageNote().isEmpty())
                message.append("\n").append(r.imageNote());
            if (r.code()) {
                if (!r.scripting().isEmpty())
                    message.append("\n\nSCRIPTING SKILL (reply with one ```groovy block)\n").append(r.scripting());
                else
                    print("[scripting skill not found - use 'Skills folder' to choose where it lives]\n");
            } else {
                message.append("\n\n").append(CASE_INSTRUCTIONS);
            }

            var cardsOrgan = choice.organ();
            var outcome = AnythingLlm.answer(
                    text -> client.chat(choice.slug(), text, png),
                    message.toString(),
                    () -> r.skillsDir() == null ? null : Organs.cards(r.skillsDir().resolve("qupath-pathology"),
                            cardsOrgan, r.question() + " " + classNames(r.context()), Organs.CARD_BUDGET),
                    info.documents(), minScore, fallback, !r.code());

            var reply = outcome.reply();
            var listing = describe(reply.sources(), minScore);
            String label = outcome.label().isEmpty() ? "" : "*** " + outcome.label() + " ***\n\n";
            Platform.runLater(() -> {
                output.accept(label + reply.text() + "\n");
                sourcesArea.setText(listing);
                sourcesArea.positionCaret(0);
                sourcesPane.setText("Retrieved sources (" + reply.sources().size() + ")");
                sourcesPane.setExpanded(!reply.sources().isEmpty());
                finished.accept(label + reply.text() + "\n\n### Retrieved sources\n\n" + listing);
            });
        }, done);
    }

    private static String classNames(String context) {
        return java.util.regex.Pattern.compile("class=([^,]+)").matcher(context).results()
                .map(m -> m.group(1)).filter(c -> !c.equals("none")).distinct()
                .collect(java.util.stream.Collectors.joining(" "));
    }

    /** Numbered from 0, as AnythingLLM numbers the passages it gives the model. */
    static String describe(List<AnythingLlm.Source> sources, double minScore) {
        if (sources.isEmpty())
            return "None returned.";
        var sb = new StringBuilder();
        for (int i = 0; i < sources.size(); i++) {
            var s = sources.get(i);
            sb.append("[CONTEXT ").append(i).append("] ").append(s.title());
            if (!Double.isNaN(s.score())) {
                sb.append(String.format(" (score %.2f", s.score()));
                sb.append(s.score() < minScore ? ", weak: the model still saw it)" : ")");
            }
            String text = s.text().replaceAll("\\s+", " ");
            sb.append('\n').append(text.length() > 400 ? text.substring(0, 400) + "..." : text).append("\n\n");
        }
        return sb.toString();
    }

    /** The resolved workspace, or the one the user picks; null if they cancel. */
    private Organs.Choice chooseWorkspace(Request r) {
        var mapping = mapping();
        var choice = Organs.resolve(r.manualOrgan(), r.metadataOrgan(), r.nameHints(),
                allWords(r.organWords()), mapping);
        if (choice.slug() != null && workspaces.stream().anyMatch(w -> w.slug().equals(choice.slug())))
            return choice;
        if (reusable(choice) && workspaces.stream().anyMatch(w -> w.slug().equals(picked)))
            return new Organs.Choice(choice.organ(), picked, "picked by you");
        if (workspaces.isEmpty()) {
            output.accept("[AnythingLLM has no workspaces]\n");
            return null;
        }
        var labels = new LinkedHashMap<String, String>();
        for (var w : workspaces)
            labels.put(w.name() + "  [" + w.slug() + "]", w.slug());
        String preselect = labels.entrySet().stream().filter(e -> e.getValue().equals(DEFAULT_PREF.get()))
                .map(Map.Entry::getKey).findFirst().orElse(null);
        var dialog = new ChoiceDialog<String>(preselect, labels.keySet());
        dialog.initOwner(owner);
        dialog.setTitle("Choose a workspace");
        dialog.setHeaderText(choice.slug() == null
                ? "Which workspace should answer? (" + choice.reason() + ")"
                : "The mapped workspace '" + choice.slug() + "' no longer exists. Which one should answer?");
        var answer = dialog.showAndWait().map(labels::get).orElse(null);
        if (answer == null)
            return null;
        picked = answer;
        pickedFor = choice.organ();
        String organName = choice.organ() != null ? choice.organ() : mapping.entrySet().stream()
                .filter(e -> e.getValue().equals(answer)).map(Map.Entry::getKey).findFirst().orElse(null);
        updateLabel();
        return new Organs.Choice(organName, answer, "picked by you");
    }

    private boolean reusable(Organs.Choice choice) {
        return choice.slug() == null && picked != null && java.util.Objects.equals(choice.organ(), pickedFor)
                && !choice.reason().startsWith("several");
    }

    private static double minScore() {
        try {
            return Double.parseDouble(MIN_SCORE_PREF.get().trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            return 0.30;
        }
    }

    private void showSettings() {
        var url = new TextField(URL_PREF.get());
        url.setPrefColumnCount(28);
        var key = new PasswordField();
        key.setText(KEY_PREF.get());
        var remote = new CheckBox("Allow a server on another computer (case data would leave this one)");
        remote.setSelected(REMOTE_PREF.get());
        var fallback = new CheckBox("Use local cards when nothing is retrieved");
        fallback.setSelected(FALLBACK_PREF.get());
        var minScore = new TextField(MIN_SCORE_PREF.get());
        minScore.setPrefColumnCount(5);
        var defaultChoice = new ComboBox<String>();
        defaultChoice.setEditable(true);
        defaultChoice.setValue(DEFAULT_PREF.get());
        var status = new TextArea();
        status.setEditable(false);
        status.setPrefRowCount(4);
        status.setPrefColumnCount(40);

        var slugs = new ArrayList<String>();
        workspaces.forEach(w -> slugs.add(w.slug()));
        defaultChoice.getItems().setAll(slugs);
        var table = new VBox(4);
        var rows = new ArrayList<Map.Entry<TextField, ComboBox<String>>>();
        class Table {
            void add(String organName, String slug) {
                var name = new TextField(organName);
                name.setPromptText("organ");
                var workspace = new ComboBox<String>();
                workspace.setEditable(true);
                workspace.getItems().setAll(slugs);
                workspace.setValue(slug);
                var remove = new Button("x");
                var line = new HBox(6, name, new Label("→"), workspace, remove);
                var entry = Map.entry(name, workspace);
                remove.setOnAction(e -> {
                    rows.remove(entry);
                    table.getChildren().remove(line);
                });
                rows.add(entry);
                table.getChildren().add(line);
            }
            Map<String, String> read() {
                var out = new LinkedHashMap<String, String>();
                for (var e : rows) {
                    String name = Organs.normalize(e.getKey().getText());
                    String slug = text(e.getValue());
                    if (!name.isEmpty() && !slug.isEmpty())
                        out.put(name, slug);
                }
                return out;
            }
        }
        var editor = new Table();
        mapping().forEach(editor::add);
        var addRow = new Button("Add organ");
        addRow.setOnAction(e -> editor.add("", ""));

        var test = new Button("Test connection");
        test.setOnAction(e -> {
            status.setText("Connecting...");
            AnythingLlm client;
            try {
                client = new AnythingLlm(url.getText(), key.getText(), remote.isSelected());
            } catch (IOException ex) {
                status.setText(ex.getMessage());
                return;
            }
            var t = new Thread(() -> {
                try {
                    var list = client.workspaces();
                    Platform.runLater(() -> {
                        var sb = new StringBuilder("Connected. Workspaces:\n");
                        slugs.clear();
                        for (var w : list) {
                            sb.append("  ").append(w.name()).append("  [").append(w.slug()).append("]\n");
                            slugs.add(w.slug());
                        }
                        status.setText(sb.toString());
                        workspaces = list;
                        var current = editor.read();
                        var filled = Organs.autoFill(current, list);
                        filled.forEach((o, s) -> {
                            if (!current.containsKey(o))
                                editor.add(o, s);
                        });
                        for (var entry : rows)
                            keep(entry.getValue(), slugs);
                        keep(defaultChoice, slugs);
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> status.setText(ex.getMessage()));
                }
            }, "anythingllm-test");
            t.setDaemon(true);
            t.start();
        });

        var grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);
        grid.addRow(0, new Label("Address:"), url);
        grid.addRow(1, new Label("API key:"), key);
        grid.add(remote, 1, 2);
        grid.addRow(3, test, status);
        grid.addRow(4, new Label("Organ → workspace:"), new VBox(6, table, addRow));
        grid.addRow(5, new Label("Default workspace:"), defaultChoice);
        grid.add(fallback, 1, 6);
        grid.addRow(7, new Label("Weak source below score:"), minScore);

        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(owner);
        dialog.setTitle("AnythingLLM settings");
        var scroll = new ScrollPane(grid);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(480);
        scroll.setPadding(new javafx.geometry.Insets(8));
        dialog.getDialogPane().setContent(scroll);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.setResizable(true);
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK)
            return;
        URL_PREF.set(url.getText().trim());
        KEY_PREF.set(key.getText().trim());
        REMOTE_PREF.set(remote.isSelected());
        FALLBACK_PREF.set(fallback.isSelected());
        MIN_SCORE_PREF.set(minScore.getText().trim());
        DEFAULT_PREF.set(text(defaultChoice));
        saveMapping(editor.read());
        picked = null;
        refresh();
    }

    /** Replace a combo box's choices without losing what is in it. */
    private static void keep(ComboBox<String> box, List<String> items) {
        String value = text(box);
        box.getItems().setAll(items);
        box.setValue(value);
    }

    private static String text(ComboBox<String> box) {
        String typedValue = box.isEditable() ? box.getEditor().getText() : box.getValue();
        return typedValue == null ? "" : typedValue.trim();
    }

    private void print(String s) {
        Platform.runLater(() -> output.accept(s));
    }

    private static <T> T onFx(java.util.function.Supplier<T> supplier) throws Exception {
        var future = new CompletableFuture<T>();
        Platform.runLater(() -> {
            try {
                future.complete(supplier.get());
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });
        return future.get();
    }

    private interface Task {
        void run() throws Exception;
    }

    private void background(Task task, Runnable done) {
        var t = new Thread(() -> {
            try {
                task.run();
            } catch (Exception e) {
                print("[AnythingLLM] " + e.getMessage() + "\n");
            } finally {
                if (done != null)
                    Platform.runLater(done);
            }
        }, "anythingllm");
        t.setDaemon(true);
        t.start();
    }
}
