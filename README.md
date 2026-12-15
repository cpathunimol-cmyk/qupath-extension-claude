# QuPath LLM Assistant

Adds **Extensions > LLM Assistant > QuPath LLM Assistant…** to QuPath 0.7+. Prompts are sent, together with optional
image/selection context, to one of four backends chosen in the window's **Backend** list:

| Backend | What runs | Needs |
|---|---|---|
| Claude Code | the [`claude` CLI](https://claude.com/claude-code); it reads the skills and the attached image itself | `claude` installed and logged in (`claude auth login`) |
| Ollama (local) | any chat model you pulled into [Ollama](https://ollama.com), on this machine | Ollama running (default `http://127.0.0.1:11434`) |
| colibri (local) | [colibri](https://github.com/JustVugg/colibri): large MoE models on modest machines, hot experts on the GPU, warm ones in RAM, cold ones on disk | colibri installed (`git clone https://github.com/JustVugg/colibri ~/colibri && cd ~/colibri && ./start-here.sh`) |
| AnythingLLM (local) | an [AnythingLLM](https://anythingllm.com) workspace, which picks the model and retrieves passages from its documents | AnythingLLM running (default `http://127.0.0.1:3001`) and a Developer API key |

Generated Groovy code can be opened in the script editor for review.

## AnythingLLM (retrieval from your documents)
- **Setup:** create a Developer API key in AnythingLLM, choose **AnythingLLM (local)** as the backend, open
  **AnythingLLM settings...**, paste the key and press *Test connection*. The key is kept in QuPath's preferences.
- **One workspace per organ:** workspaces named `organ-<organ>` are mapped automatically; other names can be added to
  the table by hand. The organ comes from your selection in the window, then an `organ` or `tissue` value in the image
  metadata, then names in the request, image or project. If that isn't enough you are asked.
- **The workspace sets the model**; the extension's model list is not used.
- **System prompt:** the API takes none, so paste [anythingllm-workspace-prompt.md](anythingllm-workspace-prompt.md)
  into the workspace's chat settings to get the same behaviour as the other backends.
- **What is sent:** your question, object IDs (A1, A2...) with classes and measurements, and the image you attach.
  File, project and object names are left out. AnythingLLM keeps each chat in its database, images included.
- **Sources** are listed under the answer, numbered as the `[CONTEXT n]` the model cites. Check them: a high score
  doesn't guarantee a relevant passage.
- **Local cards:** if the workspace has no documents, or no source reaches the score set in the settings (0.30), the
  request is repeated with `qupath-pathology/SKILL.md` and the best-matching cards of the organ, and the answer is
  labelled. Cards are matched on the words of the question and class names, so name the lesion or feature.
  The fallback can be turned off.
- Only this computer is accepted as the server unless you allow otherwise in the settings.

## Local models
- The model list fills from the server (↻ reloads it). Models marked *(vision)* can read the attached region; with a
  text-only model the image is left out and the window says so.
- Local models have no file access, so the extension pastes what they need into the request: the pathology
  `SKILL.md` plus the card index of the organ named in the request or image name (image reviews), and the scripting
  `SKILL.md` plus the QP/QPEx method signatures (code requests). For colibri only the common methods and those
  matching words of the request are listed, because a CPU reads long prompts slowly.
- **Think** lets reasoning models think before answering: sometimes better, much slower (minutes on a CPU).
- **colibri menu**: *Start/Stop server*; *Run an Ollama model with colibri…* links a model Ollama already
  downloaded (GGUF of a family colibri supports, e.g. Qwen3/3.5/3.6, Qwen3-Coder, DeepSeek V4, GLM-5) and serves it
  without a second copy; *Use the model colibri's setup installed*; *Set colibri folder…* (default `~/colibri`).
  colibri started from QuPath with an imported model stops when QuPath quits.
- Answers from small local models are weaker than Claude's: check every API call and every morphological claim.

## Install via catalog
In QuPath: Extensions > Manage extensions > Manage extension catalogs, add
`https://github.com/cpathunimol-cmyk/qupath-catalog`.
In the catalog it is still listed as "QuPath Claude Code extension" (its original name), so existing installs keep
updating; this repository keeps its name for the same reason.

## Skills (pathology review and QuPath scripting)
**To build your own skills (new organs, IHC scoring, reporting templates, project conventions) see
[SKILLS.md](SKILLS.md).** The Skills folder menu also has *Create a new skill…* and *Add an organ to the pathology
skill…*. To **fill** skills from web pages, wiki pages (e.g. Libre Pathology), PDF/DOCX documents and QuPath images,
with a review step, install [QuPath Skill Builder](https://github.com/cpathunimol-cmyk/qupath-extension-skill-builder)
from the same catalog.

The window's **Skills folder** button points the extension at a folder containing `qupath-pathology/` and
`qupath-scripting/` (each with a `SKILL.md`). On first use it picks up `~/.claude/skills` if the pathology skill is
already there; otherwise it asks you to choose a folder and creates `qupath-pathology/` from a template. Use the
arrow menu > "Change skills folder..." to switch later (e.g. to a synced folder or a private git checkout shared
between machines). The extension passes this folder to `claude` by absolute path with `--add-dir`, so it works on
macOS, Windows and Linux regardless of where the folder lives.

## Build
Requires JDK 25: `./gradlew build`
