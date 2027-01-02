# The api's request log and failure reports

What the api records of each request and each failure, and how to read it. The api itself is `docs/backend.md`.

## The request log

Every request produces **exactly one record**, when its response body has finished, and that record is
the only thing the edge script writes (decision record `changes/api-request-log`). The sink writes it twice:
as one console line (bunny's Edge Scripting log in production; the console under `deno task dev:local` and
the ephemeral test backend) and as one row of the store's `request_log` table (migration 0012;
`src/request-log-store.ts`), in production and the dev rig alike. Tests collect lines instead.

```
<ISO> [<reqid>] <METHOD> <url> <status> <ms>ms v=<declared app version|-> in=<bytes|-> out=<bytes> <fields…> [errors=<tag>,…]
```

**Why the row.** bunny keeps a ring of the script's **last 100 console lines**, not a time window, so a burst
of errors pushes out everything before it. The row is the history: kept 30 days (the nightly sweep deletes
older ones, `docs/deployment.md`, "Scheduled jobs: the nightly sweep"), read with `deno task logs` (filters and
statistics: "Reading the api's log"). The columns are the request's own shape (`at`, `reqid`,
`method`, `url`, `status`, `ms`, `bytes_in`, `bytes_out`); every other fact, the declared app version included, is a key
of `fields` (the delivery record's contract, below) — one JSON object, where a key recorded once holds its value, one
recorded again an array of its values — and `errors` holds the fault tags, space-joined and each once, `NULL` when
there were none (`' ' || errors || ' ' LIKE '% fanout %'` finds one).

**The response's end waits for the row.** The sink's insert is a subrequest the platform may cut off once
the response is out, and bunny offers no `waitUntil`, so the counted response stream closes only after the
insert settled (a body-less answer is returned after it). Fire-and-forget would save that round-trip, but
whether bunny lets a post-response subrequest finish is unmeasured. A refused insert never fails the
request: it is said on a second console line, `[<reqid>] logdb=failed detail="…"` — the one exception to
one line per request. Rows are operator-only like the line, and belong to no event: deleting an event
deletes none of them.

- `url` is whole, query included (`?filename=`). The line never carries the caller's address or
  User-Agent (capability `privacy-security`).
- `ms` runs until the body finishes, so it includes the transfer. `out=` counts the bytes actually sent.
  `in=` counts the bytes a route read, or is the declared `Content-Length` (or `-`) when none was read.
  A body abandoned or broken mid-stream adds `cut=true` (and the `body-cut` fault when it broke).
- A field value is bare when it is one plain token (`[A-Za-z0-9._:/-]+`), otherwise JSON-quoted.
- `reqid` is six random hex characters per request: the key that ties a line to the same request's
  error report.

**Routes record; nothing else writes.** A handler adds `key=value` with `c.var.log.field(k, v)` and a
server fault with `c.var.log.error(tag, detail)`: the tag — one of the closed `ERROR_TAGS` in
`src/request-log.ts`, so a misspelt one does not compile — joins the record's `errors`, and the detail is
kept as a field under the tag's name (`fanout="notify: …"`). Both only buffer. Only the handler touches the
context:
- a helper takes the values it needs (path params, the token's device, the declared version, the body);
- a helper whose outcome is a failure reply **throws a `Refusal`** (`src/refusal.ts`: status, the reply body, an
  optional `fault` (tag + detail), optional fields), which `onError` answers and records;
- a best-effort helper **returns** its outcome or failure for the handler to record (`notifyMembers` →
  `{recipients, pushed, unsent, errors}`).

`deno lint`'s `no-console` holds this. The request log's write is its one exception, and the
command-line tools in `src/scripts/` and `src/dev/` opt out per file.

The fields today:

| Where | Fields |
|---|---|
| a wake (byte landing, publish) | `recipients= pushed= [unsent=<why ×n, …>]` |
| byte upload (v2) | `completed=<n>` + one wake's per completed event; `aborted=true` when the phone's body broke off (answered `400 upload aborted`: the client's network, not a 5xx) |
| manifest (v2) | `refused=older-version version=<n>` + the wake's |
| union read, event page read, … | the delivery record's (below) |
| push registration | `refused=not-attested` |
| attest | `attested=<platform>/<environment>` · `rejected="<format> (<reason> (<detail>)): <error>"` |
| renew | `refused=not-attested\|vanished` · `rejected="<platform> assertion: <error>"` |
| any 5xx or best-effort failure | `<tag>="<what>: <error>"` + `errors=<tag>` (the tags below) |
| an exception no route caught | `bugsink=<event id>` where the service reports (below), else the `uncaught` fault; answered `500 Internal Server Error` |

### The delivery record: the fields are a contract

The request log is also the **delivery record** (capability `privacy-security`, "The service records how photos are
delivered"; decision record `changes/delivery-record`): every fact about how a photo travels and how SnapSync is
used is a key of `fields`, and nothing of it lives in an operational table. Generated columns, indexes and views
will read these keys later (that change's D1), so **a key, once shipped, keeps its name and its shape**:

- **Names** are lower `snake_case`, one per fact. **Timestamps** are the wire's `Timestamp`, whole-second UTC
  (`2026-07-09T19:24:17Z`) — a phone's own clock where the fact happened on the phone. **Ids** are the strings the
  wire carries. **Yes/no** is a JSON boolean. A **per-photo list** is an array of objects (below).
- **Never refused, never trusted**: each phone fact is dropped when it does not read as its shape, and none is
  verified — the record is diagnostic. The shape is checked although nothing interprets the value, because any
  caller may send the headers and the record is kept 30 days: a closed vocabulary keeps free text (anything that
  could identify a person) out, keeps each value a short token, and gives each fact one spelling to query.

| Request | Keys | Source |
|---|---|---|
| every request | `app_version` (the line prints it in its head, as `v=`) | the version header |
| the nightly sweep (no request) | method `SWEEP`, url `sweep:/events/<id>`: `event` `outcome` (`completed` `deleted`), written with the change | the sweep |
| every app request | `device` `os` (`ios` `android`) `os_version` (`18.6`) `model` `flavour` (`release` `dev`: the same binary is promoted between tracks, so a build knows no more) `build` (digits: the build number — `run_number + 2000` on CI, `1` for a local build; left out when unreadable) `access` (`full` `limited` `none`) `network` (`unrestricted` `restricted` — metered: mobile data, a hotspot, Low Data Mode or Data Saver — `offline` `blocked`) `mobile_data` `low_power` `background` — on the upload extension's requests no `background`: Background App Refresh is UIKit's, which an extension may not link, and the same device's app requests carry it | `x-snapsync-context: <key>=<value>;…` (`src/delivery-context.ts`) |
| byte upload (event-scoped) | `kind` (`fresh`, or `resume` with a range) `from` `size` `media` (`photo` `video` `other`) · `taken` `discovered` `discovered_by` `queued` `queued_by` (phone) · `backlog` (taken before this device joined) · `uploaded_all` (the landing of a settled device's last declared photo) | route · `x-snapsync-taken` … `-queued-by` headers |
| upload probe | `offset` (what a drop kept — `0` for nothing) or `landed=true` | route |
| union read | `reader` (the verified token's device, `-` for any other reader) `served` `trigger` `from` (a delta's cursor) `to` (the position served) · `notified` `announced` (the push that caused the read, phone) | route · `x-snapsync-notified`, `-announced` headers |
| event page read | `served` `to` — nothing about the visitor | route |
| download redirect (a download starts) | `queued` `queued_by` (phone) · `backlog` (landed before the context's `device` joined; absent for a browser) | route · headers |
| received report | `position` · `delivered` once per photo: `{owner, asset, downloaded, added, by}` (phone) · `caught_up` (the position reaches the union head) | route · body |
| manifest that took | `assets` `state` (`sharing` `settled`) · `withdrawn` once per servable photo it withdrew | route |
| create | `event` `encrypted` `window_days` `open_days` `backdated` (created after its end) | route |

**Where the app's facts come from** (`:core:data`):
- **The context** — `DeliveryContext` (`data/backend`), its words the domain's `DeliveryFacts`/`ConditionFacts`: added
  by `BackendExchange` to every request and, through `transferHeaders()`, to every OS-performed transfer. The app
  reads every part; the upload extension its build, device id and mobile-data choice. The device's conditions are read
  at most once a minute: a read may hop onto the main thread.
- **Why the app acted** — `EntryPointLabel`: the label of the `Trigger` the work carries, the one every `Log` line
  shows.
- **Found** — `ledgerRow.foundAt`/`foundBy` (ledger `20.sqm`), stamped by `WalkRecord.discover`, insert-only; sent by
  `UploadRequests` with the capture date and the moment the transfer is handed over (`queued`).
- **A push** — `PlanReceiving` hands `EventUnion` a `PushNotice` (the announced position, and when the app acted).
- **Received** — `downloadAsset.downloadedAt`/`addedAt`/`addedBy` (downloads `13.sqm`), stamped by `ImportQueue`; told
  by `ReceivedTelling` through `DeliveredPhotos`, at most `DELIVERED_MAX` per report, marked once a report is
  recorded. Untold facts make a report due even at an unchanged position (`ReportDue`), so they do not wait for the
  next photo. Every report runs in the one single-flight `ReceivedPositionReport`: read, send and mark are not atomic,
  and reports side by side would each carry what none had marked yet (a burst of staged downloads sent each photo
  ~4.5×).

The device context leads the fields on the line, before what the route adds. A join and a leave add nothing: their
method and URL say who joined or left which event, and how. A **restart** — a byte upload that sends a photo from
byte 0 again (the PhotoKit extension; Android in a plain event) — is told when reading: a `fresh` attempt for a path
that already has one. Per-photo totals (attempts, first attempt to landing, throughput, bytes sent again) are joins
over a photo's records, never stored.

The fault tags:

| Tag | Fault | Request answered |
|---|---|---|
| `upstream` | a call to the store or to storage threw | `502` |
| `upstream-rejected` | storage answered a non-2xx | `502` |
| `uncaught` | an exception no route caught, where nothing reports | `500` |
| `body-cut` | the response body broke off mid-stream | as it was |
| `completion-lookup` | the byte route could not ask which events the upload completed (it wakes nobody) | `201` |
| `landing-stamp` | the byte route could not stamp the landing time | `201` |
| `tail-save` | a dropped upload's last bytes could not be kept, so its resume starts further back | as it was |
| `upload-cleanup` | a landed upload's spent tail object could not be deleted | `201` |
| `union-position` | a wake could not read the position it announces (sent without one) | as it was |
| `fanout` | a wake's fan-out failed or timed out (the write stands) | as it was |
| `fetchability` | the manifest publish could not look up which declared assets are fetchable | as it was |
| `delivery-fact` | a delivery fact the route reads from the store (`uploaded_all`, `caught_up`) could not be read; the request stands without it | as it was |
| `event-page` | the event page could not read its event | as it was |
| `store-down` · `zone-down` | `/health`: the store / the storage zone did not answer (both always checked) | `503` |

Per-push failures are not faults: they are counted by reason in `unsent=`. The byte upload is the one route
that can record several: its own, and those of the wake it caused.

## Failure reports

An exception no route caught is reported to the operator's Bugsink, project 1, the one the apps report
to (`src/error-report.ts`, over `@sentry/deno`, tagged `platform=api`). It is answered `500`, and its line carries
only `bugsink=<event id>` (capability `privacy-security`, "The service reports its own failures to the operator"). A
`Refusal` is an answer, never a report. Caught upstream and best-effort failures stay faults on the record. A day's
**5xx** reach Bugsink too, as one nightly report from the kept log (`docs/deployment.md`,
"Scheduled jobs: the nightly sweep").

- **Only the deployed service reports.** `main.ts` starts the SDK only when the bundle carries a DSN,
  which the resolver renders for `prod` and `maintenance` (`docs/deployment.md`, "What a deployment is"). `createApp`
  takes the reporter as a dependency, so a dev rig, the ephemeral backend and the tests run without one.
- **What a report carries:** the stack, the request as it arrived (URL with query, all headers: the
  browser or app, `cdn-requestcountrycode`, `cdn-ja4`) and the request's outbound calls as `fetch`
  breadcrumbs. It is tagged `reqid`, `route` (the Hono pattern) and `v`. It never carries the
  requester's address: `beforeSend` drops `user.ip_address` and every address-bearing header.
- **Per request.** The request-log middleware runs each request in `Sentry.withIsolationScope`, because
  bunny serves through `Bunny.v1.serve`, which the SDK does not instrument. `onError` captures, then
  awaits `Sentry.flush(2000)` before answering, since the isolate may freeze once the response is out.
- **Named integrations, no tracing.** `startErrorReporting` lists what may add to a report instead of taking the
  SDK's defaults, which grow with its versions: 11's would send the request's body and session counts, and put trace
  headers on the calls to Apple, Google and bunny. Cookies are left out, and a header whose name says it
  holds a secret, such as `Authorization`, arrives as `[Filtered]`. A floating promise rejection is captured too. On
  bunny the script keeps serving after one (measured; under a local `deno run` the SDK re-throws and Deno exits).
- **Readable stacks.** A frame names the bundle (`/mod.ts:<line>:<col>`). `bundle-<sha>` holds
  `main.js.map`, and the `/bugsink` skill maps frames back to `api/src` through the map of the event's
  `release`.

## Reading the api's log

bunny keeps only the Edge Script's **last 100 console lines** (a ring, not a time window), so the history is
the store's `request_log` table: one row per request, kept 30 days ("The request
log"). `deno task logs` (in `api/`, `src/scripts/logs.ts`) reads it with the read-only token:

```
secrets-env -- deno task logs                              # the last 24 h, oldest first, as console lines
secrets-env -- deno task logs --status 5xx --since 7d      # --method --path --route --event --device --reqid --v --error <tag> --errors --slow <ms> --until
secrets-env -- deno task logs --stats route                # or hour · day · error · status · version
secrets-env -- deno task logs --field network=restricted    # any delivery-record field (above)
secrets-env -- deno task logs --devices --since 30d        # each device once, at its last app version, per platform
secrets-env -- deno task logs --method SWEEP --since 7d    # what the nightly sweep completed and deleted
secrets-env -- deno task logs --live                       # the console itself, streamed (the account key)
deno task logs --db .localstore/api.db                     # a local rig's store
```

`--json` prints rows, `--limit` raises the 1000-line default (statistics read the whole window). The route a
statistic groups by is derived from the URL (ids → `:id`). `--live` reads the dashboard's undocumented
websocket; a 403 or an empty answer is the first sign it changed.
