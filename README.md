# QuPath LLM Assistant

Adds **Extensions > LLM Assistant > QuPath LLM Assistant…** to QuPath 0.7+. Prompts are sent, together with optional
image/selection context, to one of three backends chosen in the window's **Backend** list:

| Backend | What runs | Needs |
|---|---|---|
| Claude Code | the [`claude` CLI](https://claude.com/claude-code); it reads the skills and the attached image itself | `claude` installed and logged in (`claude auth login`) |
| Ollama (local) | any chat model you pulled into [Ollama](https://ollama.com), on this machine | Ollama running (default `http://127.0.0.1:11434`) |
| colibri (local) | [colibri](https://github.com/JustVugg/colibri): large MoE models on modest machines, hot experts on the GPU, warm ones in RAM, cold ones on disk | colibri installed (`git clone https://github.com/JustVugg/colibri ~/colibri && cd ~/colibri && ./start-here.sh`) |

Generated Groovy code can be opened in the script editor for review.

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
