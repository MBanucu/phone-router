# Clean code rules

After Robert C. Martin, *Clean Code* (2008). Michael directed 2026-12-18:
the code stays clean. These rules are review criteria for every PR; Muse
checks them when merging, freebuff applies them when writing.

## Names
- Intention-revealing, pronounceable, searchable names. No abbreviations
  that need decoding, no `data`/`info`/`manager`/`util` dumping grounds.
- Class names are nouns, method names are verbs. One word per concept
  across the codebase (e.g. always `endpoint`, never mixed with `address`
  for the same thing).

## Functions and classes
- Small. One function does one thing, at one level of abstraction.
  If a function needs a comment to separate sections, split it.
- Few arguments (0–2 ideal, 3 max; group into a parameter object beyond).
- No flag arguments that switch behavior; split into two functions.
- Classes have one responsibility and one reason to change. Core logic
  stays Android-free under `core/`; Android classes only adapt.
- No duplication: the third copy of a pattern gets extracted.

## Comments and formatting
- Comments explain *why*, never *what* the code already says. No commented-out
  code, no journal comments (git is the journal).
- Consistent formatting, enforced in CI via `./format.sh --check`; run
  `./format.sh` before committing Java. Vertical density: related lines
  together, blank line between concepts.

## Error handling and boundaries
- Exceptions over error codes; never return or pass `null` where an empty
  collection / `Optional` / explicit result type works.
- Validate at boundaries (network input, intents, config); trust internal
  callers. Fail fast with a message naming the violated expectation.
- Don't swallow exceptions silently; log or rethrow with context.

## Tests
- Tests are code: same cleanliness rules. One concept per test, Arrange /
  Act / Assert visible, names state the behavior (`flipRejectsStaleGeneration`).
- Fast, independent, repeatable, self-validating, timely (written first —
  see the TDD rule in AGENTS.md).

## Boy Scout rule
- Leave every file you touch cleaner than you found it — small, safe
  improvements in the same PR, called out in the PR body. No drive-by
  rewrites of unrelated code.
