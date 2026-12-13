---
name: qupath-pathology
description: Use when reviewing histopathology images or QuPath results (H&E, IHC, WSI regions). Guides descriptive morphology, differential diagnosis and reporting using the reference documents and annotated examples in this folder.
---

# QuPath pathology skill

Research-support only; never a definitive diagnosis. Always recommend confirmation by a qualified pathologist.

## How to work
1. Read the attached image. Note stain, magnification hints and image quality.
2. Search `references/` (guidelines, grading systems, WHO/CAP protocols, papers as .md/.txt/.pdf) for criteria relevant to what you see.
3. Compare with `examples/` (image + a same-named `.md` note giving the confirmed finding and key features).
4. Reply with: **Description** -> **Differential (ranked, with confidence)** -> **Evidence used (file names)** -> **Limitations / suggested stains or sampling**.

## Folder layout
- `references/INDEX.md`: one line per organ folder.
- `references/<organ>/INDEX.md`: a `Keywords: ...` line (words that point to this organ, any language), then one
  line per card: `[Title](file.md) - key features` + `DDx: ... · IHC: ...`. Local models only see these lines.
- `references/<organ>/<entity>.md`: one card per entity (definition, microscopy, grading, DDx, IHC, pitfalls, source).
- `examples/<organ>/case01.png` + `case01.md` (diagnosis, grade, features, pitfalls).
See https://github.com/cpathunimol-cmyk/qupath-extension-claude/blob/main/SKILLS.md

## Local conventions (edit me)
- Preferred grading systems:
- Reporting language:
- Tissue types / projects in scope:
