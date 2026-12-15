# Building skills for QuPath LLM Assistant

A **skill** is a folder of plain-text instructions and reference material that the assistant uses when it answers.
Skills are how you teach it your grading systems, your lab's conventions, your reporting style and the QuPath API,
without retraining any model. They work with every backend (Claude Code, Ollama, colibri).

> **Shortcut:** [QuPath Skill Builder](https://github.com/cpathunimol-cmyk/qupath-extension-skill-builder) (same
> catalog) does most of this guide for you: it creates skills and organs, turns web pages, wiki pages and PDF/DOCX
> documents into reference cards (with an LLM or verbatim), exports example images from QuPath, lets you review every
> card before it's added, and rebuilds the INDEX files. This guide explains the layout it produces.

## Where skills live

Choose the folder once with **Skills folder** (arrow menu > *Change skills folder…*). It holds one sub-folder per skill:

```
skills/                          <- the folder you pick (default: ~/.claude/skills)
├── qupath-pathology/            image review (built in, extend it)
│   ├── SKILL.md
│   ├── references/
│   │   ├── INDEX.md             one line per organ
│   │   ├── skin/INDEX.md        one line per card, plus a Keywords: line
│   │   ├── skin/basal-cell-carcinoma.md
│   │   └── lung/ ...            your organs
│   └── examples/
│       ├── INDEX.md
│       └── skin/bcc-01.jpg + bcc-01.md
├── qupath-scripting/            Groovy code (built in)
│   ├── SKILL.md
│   └── references/code/         QuPath javadoc extract (classes/QP.md, QPEx.md, ...)
└── qupath-ihc-scoring/          your own skill (any name starting with qupath-)
    ├── SKILL.md
    ├── references/
    └── examples/
```

Keep the folder in git (a private repository) to share it between machines and colleagues; point each machine's
**Skills folder** at its checkout.

## SKILL.md

Every skill starts with a short frontmatter block, then the instructions:

```markdown
---
name: qupath-ihc-scoring
description: Use when scoring Ki-67, ER/PR or HER2 IHC on QuPath images or detections.
keywords: ki67, ki-67, mib1, her2, estrogen, progesteron, allred, ihc
---

# IHC scoring

Research-support only.

## How to work
1. Identify the marker and compartment (nuclear / membranous / cytoplasmic).
2. Apply the scoring rules in references/ (Allred for ER/PR, ASCO/CAP 2023 for HER2, hot-spot vs global for Ki-67).
3. If detections exist, prefer a script that counts positive cells by class over visual estimation.

## Reply format
Marker -> method -> score -> caveats.
```

- **description**: one sentence saying *when* to use the skill. Claude Code reads the skill only when this line fits
  the request, so make it specific.
- **keywords**: words that switch the skill on for local models (see below). Use stems and both languages you
  write in (`polmon, pulmonary`). A keyword matches at the start of a word (case-insensitive) in the request, the
  image name or the project name: `nevus` matches "nevus" and "nevus_01.svs", `polmon` matches "polmonare", but a
  keyword never matches inside another word. Avoid stems that begin common words (`colore` is Italian for colour).
- Write instructions as numbered steps and a fixed reply format: models follow structure better than prose.
- Say what the model must *not* do (e.g. "never give a definitive diagnosis", "use only class names from CONTEXT").

## How each backend uses skills

| | Claude Code | Ollama / colibri (local) |
|---|---|---|
| How it gets the skill | reads files itself (paths are passed with `--add-dir`) | the extension pastes text into the request (local models can't open files) |
| qupath-pathology | SKILL.md, then any card or example image it decides it needs | SKILL.md + `references/<organ>/INDEX.md` for the organ named in the request/image/project (else `references/INDEX.md`); only when an image is attached |
| qupath-scripting | SKILL.md + any javadoc file | SKILL.md + QP/QPEx method signatures (all for Ollama, common + matching for colibri); only for code requests |
| your qupath-* skills | listed with their description; read when relevant | SKILL.md pasted when a keyword matches (truncated at ~8000 characters) |

Consequences for local models:
- Put the essential rules **in SKILL.md itself**, briefly. Long material (full guidelines, papers) belongs in
  `references/` for Claude Code.
- Make each `INDEX.md` line informative on its own (entity, key features, DDx, IHC): for a local model, the index
  *is* the reference.
- Small models have small context windows; every pasted page slows CPU inference (colibri reads a prompt at a few
  tokens per second on a CPU).

## Adding an organ to the pathology skill

Use **Skills folder > Add an organ to the pathology skill…**, or by hand:

1. Create `qupath-pathology/references/<organ>/INDEX.md`:
   ```markdown
   # Lung - reference cards

   Keywords: polmon, pulmonary, bronch, nsclc, adenocarcinoma

   - [Lung adenocarcinoma](lung-adenocarcinoma.md) - lepidic/acinar/papillary/micropapillary/solid patterns, TTF-1
     DDx: metastatic adenocarcinoma, mesothelioma · IHC: TTF-1 +ve, napsin A +ve
   ```
2. Add one card per entity (`lung-adenocarcinoma.md`): definition, microscopy, grading, DDx, IHC, pitfalls, source.
3. Add example images to `examples/<organ>/` with a same-named `.md` note (diagnosis, grade, what to look at).
4. Add a line for the organ to `references/INDEX.md` and `examples/INDEX.md`.

The organ is picked up automatically: its folder name and its `Keywords:` line route local models to it.

## Creating your own skill

Use **Skills folder > Create a new skill…** (it asks for a name and keywords and writes a template), or create
`qupath-<name>/SKILL.md` by hand with the frontmatter above. Ideas:

- `qupath-ihc-scoring`: marker-specific scoring rules and thresholds.
- `qupath-reporting`: your lab's synoptic report template and language.
- `qupath-qc`: what makes a slide or region unusable (folds, blur, pen marks) and how to say so.
- `qupath-project-<name>`: class names, measurements and conventions of one study, so scripts use them correctly.

## Sources and licences

Only add material you may use: your own notes, open-licence sources (keep their licence and attribution in the card)
and images you have rights to. Never put patient-identifiable data in a skill. Keep the skills repository private
if it contains anything under a non-commercial or no-redistribution licence.

## Checking a skill

Ask the same question with and without the skill (rename the folder temporarily) and compare. With Claude Code,
the answer's "Evidence used" line should name your files. With local models, keep requests short and name the
organ or marker so the keywords match.
