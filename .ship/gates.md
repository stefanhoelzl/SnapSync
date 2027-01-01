No agent checks. Every check is a command, and commands run in `.github/workflows/ci.yml`, whose Linux gate (`build`)
`/ship` also calls before the PR exists (`light: true`; `docs/agents.md` §2).
