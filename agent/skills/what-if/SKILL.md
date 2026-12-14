---
name: what-if
description: "The workflow for a what-if scenario on a definition: remove a criterion, change the period, use a code list, or write a new definition, and compare it with the original. Covers the smallest edit, checking and running it, reporting what-if figures apart from official ones, offering the CQL that ran, and saving the change as a draft with a Specification Explorer link. Load it before editing or running any CQL."
---

<!--
  AGENT-INLINE-EXPERIMENTS, AGENT-CQL-REVIEW, AGENT-SAVE-DRAFT-LIBRARY — the workflow for "what if we changed the
  definition?", and for keeping the change as a draft.
  A runtime asset: the agent loads it verbatim through get_skill.
-->

# Running a what-if scenario on a definition

The user wants to see what changes if the definition changes: remove an exclusion, widen the period,
use a different code list. You edit the CQL, and `compare_cql` runs both versions.
Nothing is saved unless the user asks to keep it as a draft, so nothing official changes.

## 1. Start from the CQL as written

Call `get_definition` for the library the user chose. The `cql` it returns is the baseline. Keep it
unchanged: it is `baseline_cql` for every call below.

## 2. Make the smallest edit that does what the user asked

Load `cql-authoring` before you write CQL.

- **Remove a criterion:** delete that one condition from the one define. Leave every other define as is.
- **Change the period:** change nothing in the CQL. Pass `period_start` and `period_end`.
- **Use a code list:** declare the codes in the CQL (`codesystem`, `code`) and test membership against
  them in place of the value set. Do not invent codes: use the ones the user gave you, or look them up
  with `value_sets_with_code` and `list_value_sets`.
- **A new definition:** write a whole library, with a `library` header and the population defines.

Keep the library header as written when editing. Then `find_results`, the measure's declared scoring
and its includes all still apply.

## 3. Check the CQL

Call `check_cql` with the edited CQL and `baseline_cql`. Fix every diagnostic it reports. Then run it.
You do not need the user's review first.

## 4. Run both and compare

Call `compare_cql` with `baseline_cql`, the edited `cql` and the period. It
recomputes both versions from the data as it is now, so every difference comes from the edit alone.

Report:

- Each population before and after, and how many patients entered and left it.
- The score before and after, each with its own numerator and base.
- That these are what-if figures, computed inline and not saved. Never call them the official
  result. The official result is the one `find_results` found, and it may be from an earlier date.

Say in plain language what the edit changed, and that you wrote it. Offer to show the exact CQL that ran
(the `diff` for an edit, the whole library for a new definition). It is in the tool's answer.

## 5. Save it as a draft, when the user asks

Offer this after a comparison: the user may keep the changed measure and open it in the Specification Explorer. Save only
when they say yes. A draft is the user's own work in their own folder. It is never the measure's official result,
and it is not in the environment's knowledge.

1. Give the draft a new name in its library header, and a version, such as
   `library HypertensionBPControl130 version '0.1.0'`. Change nothing else. The tool refuses a name the
   environment's knowledge holds.
2. Call `save_library` with the CQL, `base` set to the library you started from, and `dry_run` true.
3. Show the user what it will save: the new header, the folder, and that the measure keeps the base measure's
   scoring and populations. Fix whatever it refuses.
4. Save only after the user agrees: the same call without `dry_run`. Pass `define` to open the link on the define
   you changed.
5. Give the user the link. It opens the draft in the Specification Explorer's Specification view, which runs it as them in the
   default environment.

## Notes

- A removed exclusion can leave a population's own count unchanged yet change the score. The score is
  counted inside the cascade and a population is not. Say so when it happens.
- Running is slower than reading a saved result: both versions are computed from source.
- To try another change, start again from `baseline_cql`, not from the last what-if, unless the
  user asks to build on it.
