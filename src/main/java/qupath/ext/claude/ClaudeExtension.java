package qupath.ext.claude;

import javafx.scene.control.MenuItem;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.extensions.QuPathExtension;

public class ClaudeExtension implements QuPathExtension {

    private ClaudeStage stage;

    @Override
    public void installExtension(QuPathGUI qupath) {
        var item = new MenuItem("QuPath LLM Assistant...");
        item.setOnAction(e -> {
            if (stage == null)
                stage = new ClaudeStage(qupath);
            stage.show();
            stage.toFront();
        });
        qupath.getMenu("Extensions>LLM Assistant", true).getItems().add(item);
    }

    @Override
    public String getName() {
        return "QuPath LLM Assistant";
    }

    @Override
    public String getDescription() {
        return "Ask an LLM (Claude Code, or a local model via Ollama, colibri or AnythingLLM) about the current image/project and generate Groovy scripts.";
    }
}
