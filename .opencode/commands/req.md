---
description: Give the Architect a new requirement (argument: the requirement text)
agent: architect
---

New requirement for the Architect:

<requirement>
$ARGUMENTS
</requirement>

If the text inside `<requirement>` is empty or blank, do nothing else: ask the human (with the `question` tool or a plain question) to provide the requirement text and stop.

Otherwise follow your procedure for a new requirement: review it first (contradictions, ambiguities, considerations, suggestions), ask the human anything that needs a decision, and only then update
the documents in `docs/` and create the new tasks.
