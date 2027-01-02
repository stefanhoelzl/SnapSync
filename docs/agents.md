# Agent instructions and tooling

How the instructions coding agents load are organised, and the agent tooling this repo carries (`/ship`'s
`.ship/`, the OpenSpec skills). Explanation, not contract.

## What goes in `AGENTS.md`

The root `AGENTS.md` loads into **every** session, so every line costs every session. A line stays there only if a
session that loads nothing else would **do damage or waste a cycle** without it: the mission, the traps, the
runbook index, the build commands, the workflow rules, the harness limits. Everything else is reached on demand,
and where it goes depends on what it is:

| kind | home | loads |
|---|---|---|
| a task you start (a device, a Mac, a release) | a skill under `.claude/skills/`, pointed at from the root's *Runbooks* block | when its description matches, or when the pointer is followed |
| facts tied to one directory | a nested `AGENTS.md` in that directory (`app/ios/`, `adapter/ios/`, `iosApp/`) | when a file there is read |
| explanation: why, history, mechanics | `docs/`, one file per task | when a pointer is followed |

The root carries no per-module inventory. The module graph is `architecture/modules.md` (generated), its groups and
laws are `docs/architecture.md`, "The core and its layers" and "The laws", and grep finds where a class lives. Do not
grow an inventory: it drifts, nothing gates it, and every session pays for it (one reached 65 KB, 58% of the file).

**A doc is cut by task, and stays readable whole.** An agent reads the file for its work, not all of `docs/`. One that
grows well past about 8 000 words is split by task. No check measures it: a size gate would push people to drop a
reason to pass. A pointer into `docs/` is the file and the quoted heading; `DocPointersTest` holds both to exist.

`RunbookSkillsTest` (`:test:architecture`) holds the *Runbooks* block's pointers to skills that exist.

## `/ship` and `.ship/`

`/ship` is a **global** skill (`~/.claude/skills/ship/`), not a file in this repo. Everything that varies per repo
lives in `.ship/`:

- `gates.md`: the checks only an agent can judge (none today; never a command);
- `pr-title.md`: the App Store title policy;
- `post-merge.md`: the Bugsink resolve;
- `config.json`: only for non-default settings (none today).

**No build runs locally for a ship.** While it waits in the queue, `/ship` pushes the branch to `ship-gate/<branch>` and
calls `ci.yml` there with `light: true`: the Linux gates (`build`, `metadata`, `api-test`, `migration-rehearsal`,
`site-build`) without the platform ones, which carry `if: ${{ !inputs.light }}`. A new gate that needs a Mac or an
emulator carries it too. The PR's own CI is always the full one.

The hook contract is `~/.claude/skills/ship/hooks.md`. Read it before editing any of them, and do not add another
file expecting ship to read it.

The branch ruleset is **live-only**: ship owns it as an exhaustive baseline and there is no committed copy to edit.
Read it with `gh api repos/stefanhoelzl/SnapSync/rulesets`. Required-check contexts accumulate from what actually
ran on a PR; dropping one is a deliberate, confirmed act inside `/ship` (`docs/deployment.md`, "CI").

## OpenSpec tooling

- **The CLI is not installed.** There is no global binary and no `package.json`. Invoke it through npx, pinned to
  the version CI uses: `npx --yes @fission-ai/openspec@2.5.0 <cmd>` (e.g. `… validate --specs --strict`, as
  `.github/workflows/ci.yml` runs it). The generated skills say bare `openspec …`; translate each call.
- **The `openspec` and `openspec-*` skills are generated**, into `.agents/skills/`, with a relative link to each in
  `.claude/skills/` for Claude Code. This repo's own skills stay real directories in `.claude/skills/`. There are no
  slash commands beside them: `/openspec-propose` is the skill itself. Regenerate with
  `npx --yes @fission-ai/openspec@2.5.0 update` (`--dry-run` previews it) and commit the output verbatim.
  `skillsScope: project` in `openspec/config.yaml` keeps the skills in the repo; without it an interactive `update`
  offers to move them to the home directory, where no other machine gets them. The output assumes the machine-global
  profile (`~/.config/openspec/config.json`) is `core`, which is the default; a custom profile generates another set,
  and `… config profile core` restores it.
- **Regenerating is a no-op today, and must stay one**: the generated skills are byte-identical to the CLI's output, so
  `update --force` changes nothing. `update --force` silently deletes a gate hand-patched into a `SKILL.md`, with a
  green run. Anything an archive must *enforce* belongs in `openspec/config.yaml`'s `context:` block, which is
  hand-authored, injected into every OpenSpec agent, and the one surface `update` does not rewrite.
- **`openspec validate --specs --strict` checks structure, not truth.** It asks whether a spec has a Purpose,
  Requirements, and SHALL/WHEN/THEN with a scenario, and (since CLI 1.14.1) whether each requirement's text stays
  within 500 characters; it has never opened a `.kt` file. It passes on a tree whose specs the code contradicts
  (measured with 28 audited drifts, four of them specs contradicting themselves within one file). Green means
  well-formed. It does not mean true, and nothing in CI does.

## Harness limits, with their history

The root states the rules; this is why they are rules.

- The Bash tool's 10-minute cap clamps **silently**: `/ship`'s 15-minute merge wait was killed at 10 minutes on 26
  consecutive ships (July–August 2026), and the escalating `timeout` values tried in response (1.2M, 1.5M, 1.8M,
  3M ms) all clamped to 600 000. A background command should print one greppable result line as its last act
  (`/ship` uses `SHIP-WAIT RESULT: <status> (<reason>)`), written with `writeSync(1, …)` or an equivalent, because a
  `console.log` followed immediately by `process.exit()` is truncated when stdout is a pipe.
- A leading `cd <workspace root>` was on 45% of commands (6 517 of 14 340, measured July–August) and is always a
  no-op: every call starts at the root. The same non-persistence is why `USBMUXD_SOCKET_ADDRESS` is set in
  `.claude/settings.json` rather than exported per call.
- `ch bg` changes the command string, so a wrapped command can fall outside an `allowed-tools` grant like
  `Bash(npx:*)` and start prompting. The old standalone `ch-bg` wrapper still counts as the marker; `ch bg` is the
  canonical spelling.
