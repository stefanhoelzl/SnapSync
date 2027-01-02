// What belongs to no API version: the maintenance window, the root-mounted health route, the pure
// lifecycle derivation, and the `devices` table's two independently-written column groups.
//
// Every version-scoped route lives in that version's own file (`v2.test.ts`). Nothing here
// may reference a `/api/vN` path except where the subject IS the prefix — the maintenance gate matches
// `/api/*` deliberately, so its tests name versions to prove the prefix covers an unshipped one.

import { assert, assertEquals } from "@std/assert";
import { clockMs, deleteByMs, sweepVerdict } from "../src/lifecycle.ts";
import type { Deps, FetchLike } from "../src/app.ts";
import {
  type Db,
  putAttestation,
  putDeviceRecord,
  readAttestation,
  touchTokenExpiry,
} from "../src/db.ts";
import {
  CONFIG,
  createApp,
  createRealApp,
  D,
  E,
  joinEvent,
  NOW,
  recorder,
  rows,
  store,
  storeWithEvent,
  TOKEN,
  V2,
  ZONE,
} from "./support/harness.ts";

// Two VERSIONED paths, named here on purpose. The maintenance gate's subject IS the `/api/*` prefix — it
// matches by prefix precisely so a route added later cannot land ungated — so proving it covers a real v2
// route, and an unshipped version, is the point of these tests rather than a leak of v2 detail into a
// version-neutral file.
const BYTE_PATH = `/api/v2/files/devices/${D}/A/primary?filename=IMG_0001.HEIC`;
const DEVLIST_PATH = `/api/v2/files/devices/${D}`;

// ── The lifecycle derivation (capability `event-lifetime`) ───────────────────────────────────────────

Deno.test("deleteByMs → anchors at max(createdAt, openUntil) and adds the stamped lifetime", () => {
  const day = 24 * 60 * 60;
  const roomy = 60 * day; // a storage cap far enough out not to bind
  // A back-dated event kept open a week after its creation → anchored at the open-until date.
  assertEquals(
    deleteByMs({
      createdAt: "2026-07-01T00:00:00Z",
      startsAt: "2026-06-20T00:00:00Z",
      openUntil: "2026-07-08T00:00:00Z",
      lifetimeSeconds: day,
    }, roomy),
    Date.parse("2026-07-09T00:00:00Z"),
  );
  // A row open until before its creation (no create admits it) → anchored at createdAt.
  assertEquals(
    deleteByMs({
      createdAt: "2026-07-01T00:00:00Z",
      startsAt: "2026-05-20T00:00:00Z",
      openUntil: "2026-06-01T00:00:00Z",
      lifetimeSeconds: day,
    }, roomy),
    Date.parse("2026-07-02T00:00:00Z"),
  );
});

Deno.test("deleteByMs → never later than the storage cap past the later of the start and the creation", () => {
  const day = 24 * 60 * 60;
  // A 30-day event created at its start and kept open 30 days: the lifetime would run to 29 Sep, the cap ends it
  // 60 days after its start.
  const monthLong = {
    createdAt: "2026-07-01T00:00:00Z",
    startsAt: "2026-07-01T00:00:00Z",
    openUntil: "2026-08-30T00:00:00Z",
    lifetimeSeconds: 30 * day,
  };
  assertEquals(deleteByMs(monthLong, 60 * day), Date.parse("2026-08-30T00:00:00Z"));
  // Created ahead of its start, the cap counts from the start, not the creation.
  assertEquals(
    deleteByMs({ ...monthLong, createdAt: "2026-06-01T00:00:00Z" }, 60 * day),
    Date.parse("2026-08-30T00:00:00Z"),
  );
  // Back-dated, it counts from the creation — and a default or back-dated event keeps today's deadline.
  const backDated = {
    createdAt: "2026-07-01T00:00:00Z",
    startsAt: "2026-05-08T00:00:00Z",
    openUntil: "2026-07-31T00:00:00Z",
    lifetimeSeconds: 30 * day,
  };
  assertEquals(deleteByMs(backDated, 60 * day), Date.parse("2026-08-30T00:00:00Z"));
  // An unparseable start counts from the creation alone.
  assertEquals(
    deleteByMs({ ...monthLong, startsAt: "nope" }, 60 * day),
    Date.parse("2026-08-30T00:00:00Z"),
  );
});

Deno.test("deleteByMs → NaN when neither anchor parses", () => {
  assert(
    Number.isNaN(
      deleteByMs(
        { createdAt: "nope", startsAt: "nope", openUntil: "nope", lifetimeSeconds: 60 },
        120,
      ),
    ),
  );
});

// ── The maintenance window (`docs/backend.md`, "The request pipeline") ───────────────────────────────────────

/** The same app, built from a bundle that carries the maintenance flag. */
function windowOpen(deps: Omit<Deps, "config">) {
  return createRealApp({ ...deps, config: { ...CONFIG, maintenance: true }, now: () => NOW });
}

Deno.test("window: a device-API request is refused, and touches nothing", async () => {
  const db = await store();
  const { calls, fetchImpl } = recorder();
  const res = await windowOpen({ db, fetch: fetchImpl }).request(BYTE_PATH, {
    method: "PUT",
    body: "bytes",
    headers: { authorization: `Bearer ${TOKEN}` },
  });
  assertEquals(res.status, 503);
  // A POLL INTERVAL, not a guess at the window's length: every 503 re-issues it, so a caller that
  // honours it asks again and converges. Under-estimating is the safer error — too high would keep a
  // caller away after the service is back.
  assertEquals(res.headers.get("Retry-After"), "30");
  // Load-bearing: the pull zone caches on this, and a cached 503 would outlive the window — turning a
  // bounded, deliberate outage into an unbounded accidental one.
  assertEquals(res.headers.get("Cache-Control"), "no-store, no-cache, max-age=0");
  assertEquals(calls.length, 0);
  const rows = await db.execute(`SELECT COUNT(*) AS n FROM resources`);
  assertEquals(Number(rows.rows[0].n), 0);
  db.close();
});

Deno.test("window: it is a PREFIX, so an unshipped /api/v3 is refused too", async () => {
  // The property a closed list cannot have. `/api/v3` has no routes at all today; the point is that when
  // it does, it is gated because of where it is mounted, not because someone remembered to list it.
  const db = await store();
  const res = await windowOpen({ db, fetch: recorder().fetchImpl }).request(
    `/api/v3/events/${E}`,
    { headers: { authorization: `Bearer ${TOKEN}` } },
  );
  assertEquals(res.status, 503);
  db.close();
});

Deno.test("window: maintenance wins over the token gate", async () => {
  // Ordering, pinned in both directions. Without the flag this same request is a 401; with it the answer
  // is the truthful one — the service is down, not the caller unauthorized.
  const db = await store();
  const open = await windowOpen({ db, fetch: recorder().fetchImpl }).request(DEVLIST_PATH);
  assertEquals(open.status, 503);
  const closed = await createRealApp({ config: CONFIG, db, fetch: recorder().fetchImpl })
    .request(DEVLIST_PATH, { headers: V2 });
  assertEquals(closed.status, 401);
  db.close();
});

Deno.test("window: the root routes keep serving", async () => {
  // They read only the public `site/` prefix or nothing at all, so a schema migration has no bearing on
  // them — and taking the marketing page down for a database change would be an outage chosen for free.
  const db = await store();
  const { fetchImpl } = recorder();
  const site: FetchLike = (url, init) =>
    url.includes("/site/")
      ? Promise.resolve(new Response("<html></html>", { status: 200 }))
      : fetchImpl(url, init);
  const app = windowOpen({ db, fetch: site });
  for (
    const path of ["/", "/join", "/_astro/app.abc123.js", "/.well-known/apple-app-site-association"]
  ) {
    assertEquals((await app.request(path)).status, 200, path);
  }
  db.close();
});

Deno.test("window: /health still answers, and says the window is open", async () => {
  // Gating this would blind the step that LIFTS the window: the probe reads exactly this to tell the
  // maintenance publish from the ordinary one, which carry the same commit.
  const db = await store();
  const res = await windowOpen({ db, fetch: recorder().fetchImpl, buildSha: "same" })
    .request("/health");
  assertEquals(res.status, 200);
  assertEquals(await res.json(), { sha: "same", maintenance: true });
  db.close();
});

Deno.test("window: with the flag off, the device API is untouched", async () => {
  // The default every non-migrating deploy ships. If this ever fails, `main` is serving 503s.
  const db = await storeWithEvent();
  await joinEvent(db, E, D);
  const { calls, fetchImpl } = recorder();
  const res = await createApp({ config: CONFIG, db, fetch: fetchImpl }).request(BYTE_PATH, {
    method: "PUT",
    body: "bytes",
    headers: V2,
  });
  assertEquals(res.status, 201);
  assertEquals(calls.filter((c) => c.init.method === "PUT").length, 1);
  db.close();
});

// ── GET /health (the deploy boot probe's target) ───────────────────────────────────────────────────

Deno.test("health → reports the commit, uncacheable", async () => {
  const db = await store();
  const { fetchImpl } = recorder();
  const app = createRealApp({ config: CONFIG, db, fetch: fetchImpl, buildSha: "abc123" });
  const res = await app.request("/health");
  assertEquals(res.status, 200);
  assertEquals(await res.json(), { sha: "abc123" });
  assertEquals(res.headers.get("Cache-Control"), "no-store, no-cache, max-age=0");
  db.close();
});

Deno.test("health → the window field appears only when the window is OPEN", async () => {
  // Absence means closed, and that collapse is safe because both causes it absorbs are the same answer:
  // a bundle whose flag is false, and a bundle predating the flag — which was built before maintenance
  // mode existed, so it is necessarily serving the device API.
  const db = await store();
  const open = { ...CONFIG, maintenance: true };
  const res = await createRealApp({ config: open, db, fetch: recorder().fetchImpl, buildSha: "p" })
    .request("/health");
  assertEquals(await res.json(), { sha: "p", maintenance: true });
  db.close();
});

Deno.test("health → it reaches BOTH dependencies, not just the store", async () => {
  // The storage call is what catches a wrong zone: a BUNNY_STORAGE_ZONE that is present but names a zone that
  // does not exist would otherwise boot and probe green.
  const db = await store();
  const { calls, fetchImpl } = recorder();
  await createRealApp({ config: CONFIG, db, fetch: fetchImpl }).request("/health");
  assertEquals(calls.length, 1);
  assertEquals(calls[0].url, `${ZONE}/`);
  assertEquals(calls[0].init.method, "GET");
  db.close();
});

Deno.test("health → an unreachable store is a bare non-success, not a 200 describing itself", async () => {
  const down: Db = {
    execute: () => Promise.reject(new Error("no route to host")),
    batch: () => Promise.reject(new Error("no route to host")),
    transaction: () => Promise.reject(new Error("no route to host")),
  };
  const res = await createRealApp({ config: CONFIG, db: down, fetch: recorder().fetchImpl })
    .request("/health");
  assertEquals(res.status, 503);
  assertEquals(await res.text(), "");
});

Deno.test("health → an unreachable storage zone is a bare non-success too", async () => {
  // A wrong zone answers 404 through the native storage API. It must NOT read as an empty zone: that is
  // exactly the tolerance `storageReachable` refuses to inherit from `listDir`.
  const db = await store();
  const res = await createRealApp({
    config: CONFIG,
    db,
    fetch: recorder({ status: 404 }).fetchImpl,
  })
    .request("/health");
  assertEquals(res.status, 503);
  db.close();
});

Deno.test("health → a storage call that throws is unreachable, never an exception", async () => {
  const db = await store();
  const res = await createRealApp({
    config: CONFIG,
    db,
    fetch: recorder({ throws: true }).fetchImpl,
  })
    .request("/health");
  assertEquals(res.status, 503);
  db.close();
});

Deno.test("health → HEAD returns the headers with no body", async () => {
  const db = await store();
  const res = await createRealApp({ config: CONFIG, db, fetch: recorder().fetchImpl }).request(
    "/health",
    { method: "HEAD" },
  );
  assertEquals(res.status, 200);
  assertEquals(await res.text(), "");
  db.close();
});

Deno.test("health → a mutating method is not served by this route", async () => {
  const db = await store();
  // Driven WITH a token on purpose. The gate admits `/health` for GET/HEAD only, so an unauthenticated
  // POST stops at the token check (401) and never reaches routing — which would test the gate, not this
  // route. Past the gate, the answer is the route table's: no such entry.
  const res = await createApp({ config: CONFIG, db, fetch: recorder().fetchImpl }).request(
    "/health",
    { method: "POST" },
  );
  assertEquals(res.status, 404);
  db.close();
});

// ── The devices table's two writers (`docs/backend.md`, "Where state lives") ────────────────────────────────────────
//
// One row, two independently-written column groups. The property under test is that neither writer can
// disturb the other's fact — which no route test can show, because each route exercises only its own half.
//
// NOT COVERED HERE, and stated rather than left to be assumed: the `502` branches of `/attest/token` and
// `/attest/renew` (a verified attestation or assertion whose record cannot be persisted). Reaching either
// needs a valid App Attest attestation minted against this deployment's app id and a live challenge, and
// the committed fixture is a real device's attestation for a DIFFERENT app — so the verifier refuses it
// long before persistence is attempted. The statements below are what those branches call.

Deno.test("devices → attestation creates the row; a re-attestation leaves the push registration alone", async () => {
  const db = await store();
  await putAttestation(
    db,
    D,
    { publicKey: "k1", platform: "ios", environment: "development" },
    "t0",
    "e0",
  );
  await putDeviceRecord(db, D, { kind: "apns", token: "tok", env: "sandbox" });

  await putAttestation(
    db,
    D,
    { publicKey: "k2", platform: "ios", environment: "production" },
    "t2",
    "e2",
  );

  const [row] = await rows(db, `SELECT * FROM devices WHERE device_id=?`, [D]);
  assertEquals(row.attest_key, "k2");
  assertEquals(row.attest_env, "production");
  assertEquals(row.attest_token_expires_at, "e2");
  assertEquals(row.push_token, "tok"); // untouched by the re-attestation
  assertEquals(row.created_at, "t0"); // FIRST attested, not most recently
  db.close();
});

Deno.test("devices → a push registration leaves the attestation alone", async () => {
  const db = await store();
  await putAttestation(
    db,
    D,
    { publicKey: "k1", platform: "ios", environment: "development" },
    "t0",
    "e0",
  );
  await putDeviceRecord(db, D, { kind: "apns", token: "tok", env: "sandbox" });

  const [row] = await rows(db, `SELECT * FROM devices WHERE device_id=?`, [D]);
  assertEquals(row.attest_key, "k1");
  assertEquals(row.attest_token_expires_at, "e0");
  assertEquals(row.created_at, "t0");
  assertEquals(row.push_token, "tok");
  db.close();
});

Deno.test("devices → a registration for an unattested device affects no row", async () => {
  // What the route turns into its 401. An insert here would fabricate an enrolment.
  const db = await store();
  const { rowsAffected } = await putDeviceRecord(db, D, null);
  assertEquals(rowsAffected, 0);
  assertEquals((await rows(db, `SELECT * FROM devices`)).length, 0);
  db.close();
});

Deno.test("devices → the expiry bump reports a vanished row rather than recreating it", async () => {
  // Renewal reads, verifies, then writes. The sweep can collect the row in between; minting against a
  // record that is gone would hand out a credential nothing knows about.
  const db = await store();
  assertEquals((await touchTokenExpiry(db, D, "e9")).rowsAffected, 0);
  await putAttestation(
    db,
    D,
    { publicKey: "k", platform: "ios", environment: "production" },
    "t0",
    "e0",
  );
  assertEquals((await touchTokenExpiry(db, D, "e9")).rowsAffected, 1);
  assertEquals(
    (await rows(db, `SELECT attest_token_expires_at FROM devices WHERE device_id=?`, [D]))[0],
    { attest_token_expires_at: "e9" },
  );
  db.close();
});

Deno.test("devices → readAttestation tells absence from a stored key", async () => {
  const db = await store();
  assertEquals(await readAttestation(db, D), null);
  await putAttestation(
    db,
    D,
    { publicKey: "k", platform: "ios", environment: "development" },
    "t0",
    "e0",
  );
  assertEquals(await readAttestation(db, D), {
    publicKey: "k",
    platform: "ios",
    environment: "development",
  });
  db.close();
});

// ── The clock and the sweep verdict (capability `event-lifetime`) ────────────────────────────────────

const DAY = 24 * 60 * 60 * 1000;
/** The storage cap, seconds past the later of the start and the creation — the deployment's 60 days. */
const STORAGE_MAX_SECONDS = 60 * 24 * 60 * 60;
const ROW = {
  eventId: "e",
  name: "e",
  createdAt: "2026-06-01T00:00:00.000Z",
  startsAt: "2026-06-01T00:00:00Z",
  endsAt: "2026-06-05T00:00:00Z",
  openUntil: "2026-06-05T00:00:00Z",
  capacity: 10,
  lifetimeSeconds: 30 * 24 * 60 * 60,
};
const ENDS = Date.parse(ROW.endsAt);

Deno.test("clockMs → 3 days after the open-until date, or after a later landing or join", () => {
  assertEquals(clockMs(ROW), ENDS + 3 * DAY);
  assertEquals(clockMs({ ...ROW, lastLandedAt: "2026-06-07T00:00:00.000Z" }), ENDS + 5 * DAY);
  assertEquals(clockMs({ ...ROW, lastLandedAt: "2026-06-03T00:00:00.000Z" }), ENDS + 3 * DAY);
  assertEquals(clockMs({ ...ROW, lastLandedAt: "garbage" }), ENDS + 3 * DAY);
  assertEquals(clockMs(ROW, "2026-06-09T00:00:00.000Z"), ENDS + 7 * DAY);
  assertEquals(
    clockMs({ ...ROW, lastLandedAt: "2026-06-07T00:00:00Z" }, "2026-06-06T00:00:00Z"),
    ENDS + 5 * DAY,
  );
  // A back-dated event's clock runs from the date its host chose, not from its long-past range end.
  assertEquals(
    clockMs({ ...ROW, openUntil: "2026-06-20T00:00:00Z" }),
    Date.parse("2026-06-23T00:00:00Z"),
  );
  assert(Number.isNaN(clockMs({ ...ROW, openUntil: "nope" })));
});

Deno.test("sweepVerdict → deadline drops; finished, emptiness or the clock completes; the rest keeps", () => {
  const joined = { total: 2, active: 1, finished: false, lastJoinedAt: null };
  assertEquals(sweepVerdict(ROW, joined, ENDS + DAY, STORAGE_MAX_SECONDS), "keep");
  assertEquals(
    sweepVerdict(ROW, { ...joined, finished: true }, ENDS + DAY, STORAGE_MAX_SECONDS),
    "complete",
  );
  assertEquals(sweepVerdict(ROW, joined, ENDS + 3 * DAY + 1, STORAGE_MAX_SECONDS), "complete");
  assertEquals(
    sweepVerdict(
      ROW,
      { ...joined, lastJoinedAt: "2026-06-08T00:00:00Z" },
      ENDS + 3 * DAY + 1,
      STORAGE_MAX_SECONDS,
    ),
    "keep",
  );
  assertEquals(
    sweepVerdict(ROW, { ...joined, total: 2, active: 0 }, ENDS - DAY, STORAGE_MAX_SECONDS),
    "complete",
  );
  // Never joined: neither finished, emptiness nor the clock applies — it lives to its deadline.
  const never = { total: 0, active: 0, finished: false, lastJoinedAt: null };
  assertEquals(sweepVerdict(ROW, never, ENDS + 10 * DAY, STORAGE_MAX_SECONDS), "keep");
  // Already completed: waits for the deadline.
  assertEquals(
    sweepVerdict({ ...ROW, completedAt: "x" }, never, ENDS + 10 * DAY, STORAGE_MAX_SECONDS),
    "keep",
  );
  assertEquals(sweepVerdict(ROW, joined, ENDS + 30 * DAY + 1, STORAGE_MAX_SECONDS), "drop");
  assertEquals(
    sweepVerdict({ ...ROW, createdAt: "x", openUntil: "y" }, joined, ENDS, STORAGE_MAX_SECONDS),
    "drop",
  );
});

// @Verifies(spec = "event-lifetime", requirement = "An event's photos are deleted once it is finished, and after 30 days at the latest", scenario = "The latest day")
Deno.test("sweepVerdict → photos and joins right up to the deadline do not keep the event past it", () => {
  // Busy to the last: a landing and a join an hour before the deadline, members still sharing.
  const deadline = ENDS + 30 * DAY;
  const late = new Date(deadline - 60 * 60 * 1000).toISOString();
  const busy = { ...ROW, lastLandedAt: late };
  const counts = { total: 5, active: 4, finished: false, lastJoinedAt: late };
  assertEquals(sweepVerdict(busy, counts, deadline - 1, STORAGE_MAX_SECONDS), "keep");
  assertEquals(sweepVerdict(busy, counts, deadline + 1, STORAGE_MAX_SECONDS), "drop");
});

// @Verifies(spec = "event-lifetime", requirement = "An event's photos are deleted once it is finished, and after 30 days at the latest", scenario = "A month-long event kept open a month")
Deno.test("sweepVerdict → a month-long event kept open a month is dropped 60 days after its start", () => {
  // 1–31 July, created at its start, kept open 30 days: open until 30 August, busy to the last.
  const month = {
    ...ROW,
    createdAt: "2026-07-01T00:00:00.000Z",
    startsAt: "2026-07-01T00:00:00Z",
    endsAt: "2026-07-31T00:00:00Z",
    openUntil: "2026-08-30T00:00:00Z",
  };
  const deadline = Date.parse("2026-08-30T00:00:00Z"); // 60 days after the start, not 30 days after open-until
  const late = new Date(deadline - 60 * 60 * 1000).toISOString();
  const counts = { total: 5, active: 4, finished: false, lastJoinedAt: late };
  assertEquals(
    sweepVerdict({ ...month, lastLandedAt: late }, counts, deadline - 1, STORAGE_MAX_SECONDS),
    "keep",
  );
  assertEquals(
    sweepVerdict({ ...month, lastLandedAt: late }, counts, deadline + 1, STORAGE_MAX_SECONDS),
    "drop",
  );
});
