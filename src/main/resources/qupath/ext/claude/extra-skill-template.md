---
name: {{name}}
description: Use when ... (one sentence: what requests this skill is for; Claude Code decides from this line)
keywords: {{keywords}}
---

# {{name}}

Research-support only; never a definitive diagnosis.

## When to use
- Requests about ...

## How to work
1. ...
2. Check `references/` (put the criteria, scoring rules or protocol here as .md files, listed in references/INDEX.md).
3. Compare with `examples/` (image + same-named .md note with the confirmed result).

## Reply format
- ...

## Notes for local models
Local models (Ollama, colibri) cannot open files: they receive only this SKILL.md, pasted into the request when one
of the keywords above appears in the request, the image name or the project name. Put the rules they need here,
briefly (under ~8000 characters); keep long material in references/ for Claude Code.
