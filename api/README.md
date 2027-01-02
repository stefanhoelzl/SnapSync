# api/ — SnapSync backend

The backend: a streaming proxy (Deno/TypeScript + Hono) on **bunny Edge Scripting**, served at
`snapsync.stho.net`. It mints events, streams photo bytes from devices into a bunny storage zone,
records who shares what in a relational store (bunny Database), verifies device attestations (App
Attest, Android key attestation), wakes members with silent pushes (APNs, FCM), and proxies the
public `site/`. A download starts at its redirect; the bytes then come directly from bunny, over a
presigned S3 URL.

## Run it

```bash
deno task test          # full suite, offline: bunny mocked, SQLite in-memory, no --allow-net
deno task dev:local     # the local rig on 127.0.0.1:8080: filesystem store + real SQLite, no bunny zone
```

Also `deno fmt --check`, `deno task lint`, `deno task check`, `deno task schema:check`, which
together make up ci.yml's `api-test` gate. `deno task dev:tunnel` adds a cloudflared tunnel so a
phone can reach the rig. Reset the rig with `rm -rf api/.localstore`.

⚠️ Running `src/main.ts` directly targets the **real** zone and database. Use the rig instead.

## Where everything else is documented

- **[docs/backend.md](../docs/backend.md)**: where state lives, the device-token gate, the HTTP
  contract (routes, versions, statuses), the source layout, the tests and the local rig in depth.
- **[docs/request-log.md](../docs/request-log.md)**: what each request and failure records, and how
  to read it.
- **[docs/storage.md](../docs/storage.md)**: the manifest, the stored bytes, resumable uploads and
  the encrypted file format.
- **[docs/deployment.md](../docs/deployment.md)**: configuration (resolved deployments and secrets),
  the deploy workflow (maintenance window, boot probe, rollback), schema migrations and their safety
  rules, the nightly sweep, and the Edge Scripting limits.
- The `local-backend` skill is the runbook for pointing a device or simulator build at a local
  backend.
- User-facing behavior: `openspec/specs/`. Rationale: `openspec/changes/archive/`.
