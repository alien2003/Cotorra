# ADR 0001: Record decisions, verify heavy work in CI

Date: 2026-12-13. Status: accepted.

## Context
Cotorra is built autonomously by an agent, as PulseStages and NightBaseline were. In NightBaseline the screenshot
renders and test suites ran locally and occupied the owner's computer for hours.

## Decision
- Every decision with a lasting effect is an ADR in `docs/adr/NNNN-title.md` (context, decision, consequences,
  alternatives). Progress and the CI time table live in `docs/STATUS.md`.
- Locally only editing and short checks (CLAUDE.md, "Time budget"). Everything heavy — tests over the project,
  Robolectric and screenshots, emulators, APK builds, Walch runs — runs on GitHub-hosted runners. The repository is
  public from the first commit, so standard runners cost nothing.
- Substantive tasks are run as workflows with at most 6 concurrent agents (`.claude/settings.json`,
  `CLAUDE_CODE_WORKFLOW_MAX_CONCURRENT_AGENTS=6`, documented in the Claude Code workflows reference, "Behavior and
  limits"). Agents never build locally and never touch devices.

## Consequences
- Every change is verified by a push and a CI run; the CI wall clock (target 15 minutes) is the development loop and is
  tracked in STATUS.md.
- APKs for the watch and phone always come from CI artifacts.

## Alternatives
- Local builds as in NightBaseline: rejected, the owner's computer must stay free.
- A private repository: rejected for now; private minutes are billed and nothing in the product needs hiding.
