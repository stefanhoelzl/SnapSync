No agent checks. Every check is a command, and commands run in `.github/workflows/ci.yml`, whose Linux jobs `/ship`
also calls before the PR exists (`light: true`; `docs/agents.md`, "`/ship` and `.ship/`").
