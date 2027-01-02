import { emptyStore, enrolDevice } from "./support/db.ts";
import { type Db, insertEvent } from "../src/db.ts";
import { assert, assertEquals, assertRejects } from "@std/assert";
import { type CBORType, decodeCBOR, encodeCBOR } from "@levischuck/tiny-cbor";
import { createApp, type FetchLike } from "../src/app.ts";
import {
  b64ToBytes,
  challengeIsValid,
  mintChallenge,
  mintToken,
  type RefusalReason,
  refusalReason,
  verifyAssertion,
  verifyAttestation,
  verifyToken,
} from "../src/attest.ts";
import { type Config, readConfig } from "../src/config.ts";
import { ASSERTION_SAMPLE, ATTESTATION_SAMPLE } from "./fixtures/attestation-sample.ts";
import { CONFIG as HARNESS_CONFIG, D, E, lineSink, NOW, V2 } from "./support/harness.ts";

// The gate (capability `privacy-security`). app.test.ts wraps `createApp` so every request carries a
// token — it proves the gate does not BREAK the routes. This file uses the app RAW, and proves the gate
// is actually there: that an unauthenticated caller gets nothing, reveals nothing, and writes nothing.

const DAY = 24 * 60 * 60 * 1000;

/** A REAL attestation from a REAL device (see the fixture's header). */
const SAMPLE = ATTESTATION_SAMPLE;

/** Apple's root, taken from the source constant it ships as — never restated here. */
const APPLE_ROOT_CA = readConfig({
  BUNNY_STORAGE_ACCESS_KEY: "k",
  APNS_PRIVATE_KEY: "p",
  ATTEST_TOKEN_KEY: "t",
  BUNNY_DATABASE_URL: "libsql://example.invalid",
  BUNNY_DATABASE_AUTH_TOKEN: "dbt",
  ADMIN_NOTIFY_KEY: "a",
}).appAttestRootCa;

/** The harness's config, carrying Apple's real root so a real attestation chain verifies. */
const CONFIG: Config = { ...HARNESS_CONFIG, appAttestRootCa: APPLE_ROOT_CA };

/** The same config, but claiming the FIXTURE's app — so the real attestation's rpIdHash matches. */
const SAMPLE_CONFIG: Config = {
  ...CONFIG,
  attestAppId: `${SAMPLE.teamIdentifier}.${SAMPLE.bundleIdentifier}`,
};
/** The fixture's leaf certificate expired years ago; verify the chain at the instant it was produced. */
const SAMPLE_AT = new Date(SAMPLE.timestamp);
/** The fixture's clientData is the raw string the device hashed into its nonce. */
const SAMPLE_CHALLENGE = new TextDecoder().decode(b64ToBytes(SAMPLE.clientDataBase64));

type Call = { url: string; init: RequestInit };

/** Records upstream calls; every GET 404s and every write succeeds, unless `objects` says otherwise. */
const DB = await emptyStore();

function recorder(objects: Record<string, string> = {}) {
  const calls: Call[] = [];
  const fetchImpl: FetchLike = (url, init) => {
    calls.push({ url, init });
    const key = url.split("/snapsync-zone/")[1] ?? "";
    if ((init.method ?? "GET") === "GET") {
      // The ZONE ROOT is a listing, not an object: it is what the health route GETs to witness that the
      // zone is addressable at all. A deployed zone always answers it (it holds `site/` and `files/`),
      // so a 404 here would model a zone that does not exist — the opposite of these tests' premise.
      if (key === "") return Promise.resolve(new Response("[]", { status: 200 }));
      const body = objects[key];
      return Promise.resolve(
        body === undefined
          ? new Response(null, { status: 404 })
          : new Response(body, { status: 200 }),
      );
    }
    return Promise.resolve(new Response(null, { status: 201 }));
  };
  return { calls, fetchImpl };
}

/**
 * The app RAW, every request declaring a current app version — the version gate answers before this one, so a
 * request without it would test that gate instead (`v2.test.ts` does).
 */
const app = (objects: Record<string, string> = {}, db: Db = DB) => {
  const { calls, fetchImpl } = recorder(objects);
  const lines: string[] = [];
  const logSink = lineSink(lines);
  const raw = createApp({ config: CONFIG, db, fetch: fetchImpl, now: () => NOW, logSink });
  const request = raw.request.bind(raw);
  return {
    calls,
    lines,
    app: Object.assign(raw, {
      request: (path: string, init: RequestInit = {}) =>
        request(path, { ...init, headers: { ...V2, ...(init.headers ?? {}) } }),
    }),
  };
};

const token = await mintToken(CONFIG, D, NOW);
const bearer = { authorization: `Bearer ${token}` };

// ── The verifier is not a rubber stamp ────────────────────────────────────────────────────────────

Deno.test("attestation: a REAL attestation from a REAL device verifies", async () => {
  const result = await verifyAttestation(SAMPLE_CONFIG, {
    attestation: b64ToBytes(SAMPLE.attestationBase64),
    challenge: SAMPLE_CHALLENGE,
    keyId: b64ToBytes(SAMPLE.keyIdBase64),
    at: SAMPLE_AT,
  });
  assertEquals(result.environment, "development");
  assertEquals(result.publicKey.length, 65); // a raw uncompressed EC point
  assertEquals(result.publicKey[0], 0x04);
});

// Each of these MUST throw. A verifier that accepts them is worse than no verifier, because it would
// look like a gate while admitting anyone.
const rejects = async (
  name: string,
  mutate: (o: Record<string, unknown>) => void,
  reason: RefusalReason = "device-unverifiable",
) => {
  const opts: Record<string, unknown> = {
    attestation: b64ToBytes(SAMPLE.attestationBase64),
    challenge: SAMPLE_CHALLENGE,
    keyId: b64ToBytes(SAMPLE.keyIdBase64),
    at: SAMPLE_AT,
  };
  let config = SAMPLE_CONFIG;
  if (name === "a different app") config = CONFIG; // our real app id, not the fixture's
  mutate(opts);
  let threw: unknown = undefined;
  try {
    await verifyAttestation(config, opts as never);
  } catch (e) {
    threw = e;
  }
  assert(threw, `attestation with ${name} was ACCEPTED — the verifier is a rubber stamp`);
  // The reason the app is told: only a wrong app id is `app-not-genuine`; App Attest has no `device-modified`.
  assertEquals(refusalReason(threw), reason, `the reason told for ${name}`);
};

Deno.test("attestation: a different challenge is rejected (no replay against another nonce)", () =>
  rejects("a different challenge", (o) => {
    o.challenge = "not-the-challenge-it-was-made-for";
  }));

Deno.test("attestation: a different app is rejected (rpIdHash is not ours)", () =>
  rejects("a different app", () => {}, "app-not-genuine"));

Deno.test("attestation: a mismatched keyId is rejected", () =>
  rejects("a mismatched keyId", (o) => {
    const k = b64ToBytes(SAMPLE.keyIdBase64);
    k[0] ^= 0xff;
    o.keyId = k;
  }));

Deno.test("attestation: a tampered attestation statement is rejected", () =>
  rejects("a tampered attStmt", (o) => {
    const a = b64ToBytes(SAMPLE.attestationBase64);
    a[a.length - 40] ^= 0xff;
    o.attestation = a;
  }));

Deno.test("attestation: an expired certificate chain is rejected", () =>
  rejects("an expired chain", (o) => {
    o.at = new Date(SAMPLE_AT.getTime() + 3650 * DAY);
  }));

Deno.test("attestation: a CBOR envelope cut short, or followed by more bytes, is rejected", async () => {
  const whole = b64ToBytes(SAMPLE.attestationBase64);
  for (const length of [0, 1, 40, 1000, whole.length - 1]) {
    await rejects(`an envelope cut to ${length} bytes`, (o) => {
      o.attestation = whole.slice(0, length);
    });
  }
  await rejects("a trailing byte", (o) => {
    o.attestation = new Uint8Array([...whole, 0]);
  });
});

/** The real attestation with `extra` appended to certificate `index` of its chain, leaf first. */
function withTrailing(index: number, extra: number[]): Uint8Array {
  const envelope = decodeCBOR(b64ToBytes(SAMPLE.attestationBase64)) as Map<string, CBORType>;
  const x5c = (envelope.get("attStmt") as Map<string, CBORType>).get("x5c") as Uint8Array[];
  x5c[index] = new Uint8Array([...x5c[index], ...extra]);
  return encodeCBOR(envelope);
}

Deno.test("attestation: bytes after a certificate's end are rejected, in the leaf or above it", async () => {
  // Unsigned bytes inside the proof: the chain's signatures do not cover them, so nothing else would refuse them.
  const opts = {
    challenge: SAMPLE_CHALLENGE,
    keyId: b64ToBytes(SAMPLE.keyIdBase64),
    at: SAMPLE_AT,
  };
  // The re-encoded envelope itself is sound: with nothing appended it still verifies.
  await verifyAttestation(SAMPLE_CONFIG, { ...opts, attestation: withTrailing(0, []) });
  for (const index of [0, 1]) {
    for (const extra of [[0], [0x30, 0x00]]) {
      await assertRejects(
        () =>
          verifyAttestation(SAMPLE_CONFIG, { ...opts, attestation: withTrailing(index, extra) }),
        Error,
        "after the ASN.1 structure",
      );
    }
  }
});

// ── The assertion a renewal carries ───────────────────────────────────────────────────────────────

/** The real assertion, checked against the key the real attestation attested — the renewal, end to end. */
const assertion = async (change: Partial<Parameters<typeof verifyAssertion>[0]> = {}) =>
  await verifyAssertion({
    assertion: b64ToBytes(ASSERTION_SAMPLE.assertionBase64),
    challenge: new TextDecoder().decode(b64ToBytes(ASSERTION_SAMPLE.clientDataBase64)),
    publicKey: (await verifyAttestation(SAMPLE_CONFIG, {
      attestation: b64ToBytes(SAMPLE.attestationBase64),
      challenge: SAMPLE_CHALLENGE,
      keyId: b64ToBytes(SAMPLE.keyIdBase64),
      at: SAMPLE_AT,
    })).publicKey,
    appId: SAMPLE_CONFIG.attestAppId,
    ...change,
  });

Deno.test("assertion: a REAL assertion verifies against the key its device attested", async () => {
  await assertion();
  await assertion({ publicKey: b64ToBytes(ASSERTION_SAMPLE.publicKeySpkiBase64).slice(-65) });
});

Deno.test("assertion: another challenge, app or key, or a changed envelope, is rejected", async () => {
  const whole = b64ToBytes(ASSERTION_SAMPLE.assertionBase64);
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, [
    "sign",
    "verify",
  ]);
  const otherKey = new Uint8Array(await crypto.subtle.exportKey("raw", pair.publicKey));
  const counter = whole.slice();
  counter[counter.length - 1] ^= 1; // the signed counter is authenticatorData's tail
  await assertRejects(() => assertion({ challenge: "another" }), Error, "does not verify");
  await assertRejects(() => assertion({ appId: CONFIG.attestAppId }), Error, "not this app");
  await assertRejects(() => assertion({ publicKey: otherKey }), Error, "does not verify");
  await assertRejects(() => assertion({ assertion: counter }), Error, "does not verify");
  await assertRejects(() => assertion({ assertion: whole.slice(0, -1) }));
  await assertRejects(() => assertion({ assertion: new Uint8Array([...whole, 0]) }));
});

// ── The token ─────────────────────────────────────────────────────────────────────────────────────

Deno.test("token: a freshly minted token verifies and names its device", async () => {
  assertEquals(await verifyToken(CONFIG, await mintToken(CONFIG, D, NOW), NOW), D);
});

Deno.test("token: an expired token is refused", async () => {
  const t = await mintToken(CONFIG, D, NOW);
  assertEquals(await verifyToken(CONFIG, t, NOW + 31 * DAY), null); // TTL is 30d
  assertEquals(await verifyToken(CONFIG, t, NOW + 29 * DAY), D); // …but not a day early
});

Deno.test("token: a tampered token is refused", async () => {
  const t = await mintToken(CONFIG, D, NOW);
  const [dev, exp, sig] = t.split(".");
  // Re-pointing the token at another device invalidates the signature — a token cannot be re-aimed.
  assertEquals(await verifyToken(CONFIG, `${E}.${exp}.${sig}`, NOW), null);
  // Nor can its expiry be pushed out.
  assertEquals(await verifyToken(CONFIG, `${dev}.${Number(exp) + 999999}.${sig}`, NOW), null);
});

Deno.test("token: a token signed with a different key is refused", async () => {
  const foreign = await mintToken({ ...CONFIG, attestTokenKey: "someone-elses-key" }, D, NOW);
  assertEquals(await verifyToken(CONFIG, foreign, NOW), null);
});

Deno.test("challenge: ours is valid inside its window, invalid outside it, and forgery fails", async () => {
  const c = await mintChallenge(CONFIG, NOW);
  assert(await challengeIsValid(CONFIG, c, NOW));
  assert(!await challengeIsValid(CONFIG, c, NOW + 10 * 60 * 1000)); // 5-minute window
  assert(!await challengeIsValid(CONFIG, "9999999999.bm90LWEtc2ln", NOW)); // forged
});

// ── The gate ──────────────────────────────────────────────────────────────────────────────────────

// The GATED routes. `GET /events/<id>` and `GET /events/<id>/files` are NOT here: app builds before 0.5 read
// them with no token (`PENDING_CLEANUPS.md`, "Anonymous event reads") — see the "served without a token"
// tests below. Every WRITE, and the per-device raw listing, stays gated.
const GATED: [string, RequestInit][] = [
  ["/api/v2/events", { method: "POST", body: JSON.stringify({ name: "x" }) }],
  // The rename (capability `manage-membership`) lands on the SAME path shape as the ungated marker read, so
  // it is the closest call in this list: only the `publicRead` method check separates them. Pinned here
  // so relaxing that check can never silently open a write.
  [`/api/v2/events/${E}`, { method: "PATCH", body: JSON.stringify({ name: "x" }) }],
  [`/api/v2/events/${E}/devices/${D}`, { method: "PUT" }],
  [`/api/v2/events/${E}/devices/${D}/manifest`, { method: "PUT", body: "{}" }],
  [`/api/v2/events/${E}/devices/${D}`, { method: "DELETE" }],
  [`/api/v2/events/${E}/files/devices/${D}`, {}],
  [`/api/v2/files/devices/${D}`, {}],
  [`/api/v2/events/${E}/files/devices/${D}/A/primary?filename=x.jpg`, {
    method: "PUT",
    body: "bytes",
  }],
  [`/api/v2/files/devices/${D}/A/primary?filename=x.jpg`, { method: "PUT", body: "bytes" }],
  [`/api/v2/devices/${D}`, { method: "PUT", body: "{}" }],
];

// @Verifies(spec = "privacy-security", requirement = "Anything but a genuine app is refused, even with the link", scenario = "A script tries to add a photo")
Deno.test("gate: EVERY route refuses an unauthenticated request, and touches no storage", async () => {
  for (const [path, init] of GATED) {
    const { calls, app: a } = app();
    const res = await a.request(path, init);
    assertEquals(res.status, 401, `${init.method ?? "GET"} ${path} was not gated`);
    assertEquals(
      calls.length,
      0,
      `${init.method ?? "GET"} ${path} touched storage while unauthenticated`,
    );
  }
});

Deno.test("gate: EVERY route accepts a valid token", async () => {
  // The config route additionally requires an ATTESTATION RECORD, and answers 401 without one
  // (capability `privacy-security`). That is a route-level refusal, not the gate's — enrol the device
  // so this test keeps asserting what it is about: that a valid token is never rejected by the GATE.
  // In a store of its OWN: enrolling into the shared one would leak into the "never attested" tests below
  // and make them pass for the wrong reason.
  const enrolled = await emptyStore();
  await enrolDevice(enrolled, D);
  for (const [path, init] of GATED) {
    const { app: a } = app({
      [`events/${E}/metadata.json`]: JSON.stringify({ eventId: E, name: "x", createdAt: "t" }),
    }, enrolled);
    const res = await a.request(path, { ...init, headers: bearer });
    assert(res.status !== 401, `${init.method ?? "GET"} ${path} rejected a VALID token`);
  }
  enrolled.close();
});

Deno.test("gate: an expired token is refused like no token at all", async () => {
  const stale = await mintToken(CONFIG, D, NOW - 31 * DAY);
  const { calls, app: a } = app();
  const res = await a.request(`/api/v2/files/devices/${D}/A/primary?filename=x.jpg`, {
    method: "PUT",
    body: "bytes",
    headers: { authorization: `Bearer ${stale}` },
  });
  assertEquals(res.status, 401);
  assertEquals(calls.length, 0); // and the photo bytes were never streamed upstream
});

Deno.test("gate: the event marker and union reads are served WITHOUT a token", async () => {
  // These two reads are authorized by eventId-possession alone, so app builds that send no token can fetch
  // them. A missing event is a 404, not a 401 — existence-probing by a tokenless caller is the accepted,
  // eyes-open consequence of opening them.
  const { app: a } = app(); // no marker → the event does not exist
  assertEquals((await a.request(`/api/v2/events/${E}`)).status, 404); // NOT 401
  assertEquals((await a.request(`/api/v2/events/${E}/files`)).status, 404); // NOT 401
});

Deno.test("gate: the maintenance window is answered BEFORE this gate", async () => {
  // Ordering, pinned where the closed list lives — because this gate's contract is "every route needs a
  // token except these", and a 503 that pre-empts it is a second thing that answers before a handler.
  // It is not an addition to the ungated set: `/api/*` stays gated, it simply stops earlier while a
  // deploy window is open (`docs/backend.md`, "The request pipeline").
  const { calls, fetchImpl } = recorder();
  const open = createApp({
    config: { ...CONFIG, maintenance: true },
    db: DB,
    fetch: fetchImpl,
    now: () => NOW,
  });

  // No token: 503, not 401. The service is unavailable; the caller's credentials are not what is wrong.
  assertEquals((await open.request(`/api/v2/events/${E}`)).status, 503);
  // A VALID token does not get past it either — this is not an authorization decision.
  assertEquals(
    (await open.request(`/api/v2/events`, { method: "POST", headers: bearer, body: "{}" })).status,
    503,
  );
  // Even the token ISSUERS, which are ungated by the closed list below, are inside the window: they
  // write a `devices` row, so they are exactly what must not run against a migrating store.
  assertEquals((await open.request("/api/v2/attest/challenge")).status, 503);
  // And nothing upstream was touched for any of them.
  assertEquals(calls.length, 0);

  // The same three requests without the flag: the closed list decides, exactly as it does today.
  const { app: closed } = app();
  assertEquals((await closed.request(`/api/v2/events/${E}`)).status, 404); // ungated read, no such event
  assertEquals(
    (await closed.request(`/api/v2/events`, { method: "POST", body: "{}" })).status,
    401,
  ); // gated write, no token
  assertEquals((await closed.request("/api/v2/attest/challenge")).status, 200); // ungated issuer
});

Deno.test("gate: /health is served WITHOUT a token, and only at the root", async () => {
  // The ungated set is a CLOSED LIST, so its members are pinned in BOTH directions. `/health` is the
  // deploy probe's target (`docs/deployment.md`, "Boot probe and `/health`"): a probe cannot hold a device token, and
  // requiring one would make the probe prove attestation rather than boot.
  const { app: a } = app();
  const res = await a.request("/health");
  assertEquals(res.status, 200); // NOT 401
  assertEquals((await a.request("/health", { method: "HEAD" })).status, 200);

  // Served at the ROOT only. The gate normalises a leading `/api/vN` before its checks, so this path is
  // ADMITTED by the gate and then simply has no route — a 404, never a 200 and never a 401. That is the
  // same accepted shape `/`, `/join` and the AASA already have.
  assertEquals((await a.request("/api/v2/health")).status, 404);
});

Deno.test("gate: /health opens no mutating method", async () => {
  const { app: a } = app();
  for (const method of ["POST", "PUT", "DELETE", "PATCH"]) {
    const res = await a.request("/health", { method, body: "{}" });
    assert(res.status !== 200, `${method} /health was served`);
  }
});

// @Verifies(spec = "privacy-security", requirement = "Anything but a genuine app is refused, even with the link", scenario = "A browser holding the link")
Deno.test("gate: opening the reads opens no WRITE — mutating /events/<id>/… stays gated", async () => {
  const { app: a } = app();
  assertEquals((await a.request("/api/v2/events", { method: "POST", body: "{}" })).status, 401);
  assertEquals(
    (await a.request(`/api/v2/events/${E}/devices/${D}`, { method: "PUT", body: "{}" })).status,
    401,
  );
  assertEquals(
    (await a.request(`/api/v2/events/${E}/devices/${D}`, { method: "DELETE" })).status,
    401,
  );
  // A POST to the ungated READ paths themselves is a mutating method → still gated.
  assertEquals((await a.request(`/api/v2/events/${E}`, { method: "POST" })).status, 401);
  assertEquals((await a.request(`/api/v2/events/${E}/files`, { method: "POST" })).status, 401);
  // …and so is the rename, which is a real handler on exactly the ungated read's path (capability
  // `manage-membership`). Reading an event un-attested must never imply renaming it.
  assertEquals(
    (await a.request(`/api/v2/events/${E}`, {
      method: "PATCH",
      body: JSON.stringify({ name: "x" }),
    }))
      .status,
    401,
  );
  // The per-device RAW listing has no web consumer and stays gated (defense in depth).
  assertEquals((await a.request(`/api/v2/files/devices/${D}`)).status, 401);
});

// ── No admin key ─────────
//
// A valid device token is the ONLY credential this backend accepts. These pin that an admin key authorizes
// NOTHING.

Deno.test("gate: the retired admin key authorizes nothing", async () => {
  const { calls, app: a } = app();
  const stale = { authorization: "Bearer test-admin-key" };
  // Event creation…
  assertEquals(
    (await a.request(`/api/v2/events`, { method: "POST", body: "{}", headers: stale })).status,
    401,
  );
  // …a device-manifest PUT (join)…
  assertEquals(
    (await a.request(`/api/v2/events/${E}/devices/${D}`, {
      method: "PUT",
      body: "{}",
      headers: stale,
    })).status,
    401,
  );
  // …and a leave.
  assertEquals(
    (await a.request(`/api/v2/events/${E}/devices/${D}`, { method: "DELETE", headers: stale }))
      .status,
    401,
  );
  assertEquals(calls.length, 0); // every one refused before any upstream read
});

Deno.test("gate: OPTIONS is answered without a token (the pull zone may answer it anyway)", async () => {
  const { app: a } = app();
  const res = await a.request(`/api/v2/files/devices/${D}/A/primary`, {
    method: "OPTIONS",
  });
  assertEquals(res.status, 204);
  assertEquals(res.headers.get("Allow"), "PUT, OPTIONS"); // still no resumable → plain PUT
});

Deno.test("gate: the marketing page at / is served without a token", async () => {
  const { calls, app: a } = app({ "site/index.html": "<!doctype html>hi" });
  const res = await a.request("/");
  assertEquals(res.status, 200); // NOT 401 — `web-site` is on the closed ungated list
  // It is admitted without a token and served by proxying the PUBLIC `site/` prefix (capability
  // `web-site`) — exactly one storage GET, of the public page, never the gated user data.
  assertEquals(calls.length, 1);
  assertEquals(calls[0].url.endsWith("/site/index.html"), true);
});

Deno.test("gate: the / exception is exact-path and GET/HEAD-only — it leaks to nothing else", async () => {
  const { app: a } = app();
  // A non-root path is still gated, even for GET… (`/api/v2/events/<id>` and `…/files` are ungated by their OWN
  // exception now, so use a GET route that is still gated — the per-device raw listing.)
  assertEquals((await a.request("/api/v2/events")).status, 401);
  assertEquals((await a.request(`/api/v2/files/devices/${D}`)).status, 401);
  // …a path that merely begins with "/" but is not exactly "/" is not admitted…
  assertEquals((await a.request("/index.html")).status, 401);
  // …and a mutating method on "/" is gated, not served.
  assertEquals((await a.request("/", { method: "POST" })).status, 401);
});

Deno.test("gate: the event link's AASA is served without a token", async () => {
  const { calls, app: a } = app();
  const res = await a.request("/.well-known/apple-app-site-association");
  // NOT 401 — Apple's CDN and the device fetch this with no Authorization header and cannot be made to
  // send one, so gating it would silently defeat EVERY event link (capability `invite-link`).
  assertEquals(res.status, 200);
  assertEquals(calls.length, 0); // and serving it reads no storage
});

Deno.test("gate: the event link's asset links are served without a token", async () => {
  const { calls, app: a } = app();
  const res = await a.request("/.well-known/assetlinks.json");
  // NOT 401 — Android's link verifier fetches it with no Authorization header, as Apple's CDN does the AASA.
  assertEquals(res.status, 200);
  assertEquals(calls.length, 0);
  assertEquals((await a.request("/.well-known/assetlinks.json/x")).status, 401);
  assertEquals((await a.request("/.well-known/assetlinks.json", { method: "POST" })).status, 401);
});

Deno.test("gate: the /join download page is served without a token", async () => {
  const { calls, app: a } = app({ "site/join/index.html": "<!doctype html>join" });
  const res = await a.request("/join");
  await res.body?.cancel();
  assertEquals(res.status, 200); // NOT 401 — its entire audience has no app, and so no attestation
  // Admitted without a token and served by proxying the PUBLIC site/ prefix — one storage GET.
  assertEquals(calls.length, 1);
  assertEquals(calls[0].url.endsWith("/site/join/index.html"), true);
});

Deno.test("gate: the event-link exceptions are exact-path and GET/HEAD-only — they leak to nothing else", async () => {
  const { app: a } = app();
  // A path that merely BEGINS with an admitted one is not admitted…
  assertEquals((await a.request("/joinx")).status, 401);
  // `/join/<one segment>` is the event's own page (admitted); anything deeper is not.
  assertEquals((await a.request("/join/anything/deeper")).status, 401);
  assertEquals((await a.request("/.well-known/other")).status, 401);
  assertEquals((await a.request("/.well-known/apple-app-site-association/x")).status, 401);
  // …and a mutating method on either is gated, not served.
  assertEquals((await a.request("/join", { method: "POST" })).status, 401);
  assertEquals((await a.request("/join/anything", { method: "POST" })).status, 401);
  assertEquals(
    (await a.request("/.well-known/apple-app-site-association", { method: "POST" })).status,
    401,
  );
});

Deno.test("gate: the event page's read is admitted exactly — GET/HEAD on its one path shape, nothing else", async () => {
  // Decision record `changes/separate-event-page-from-device-api`: a browser cannot attest, so the page's read
  // sits with the root routes. Admitted means "reaches the route" — the event is absent here, so 404, not 401.
  const { app: a } = app();
  const photos = `/web/events/${E}/photos`;
  assertEquals((await a.request(photos)).status, 404);
  assertEquals((await a.request(photos, { method: "HEAD" })).status, 404);
  for (const method of ["POST", "PUT", "DELETE", "PATCH"]) {
    assertEquals((await a.request(photos, { method })).status, 401, method);
  }
  assertEquals((await a.request(`${photos}/x`)).status, 401, "deeper");
  assertEquals((await a.request(`/web/events/${E}`)).status, 401, "shallower");
  assertEquals((await a.request(`/web/events/${E}/photosx`)).status, 401, "prefix");
});

Deno.test("gate: a gated GET is never cacheable (the pull zone does not vary on Authorization)", async () => {
  // Load-bearing for AUTHORIZATION, not just freshness: the CDN forwards `Authorization` but does not
  // key its cache on it, so a cacheable gated response would be served to a DIFFERENT device.
  const { app: a } = app();
  const res = await a.request(`/api/v2/files/devices/${D}`, { headers: bearer });
  assertEquals(res.headers.get("Cache-Control"), "no-store, no-cache, max-age=0");
});

// ── The versioned prefix (`docs/backend.md`, "HTTP API (v2, current)") ──────────────────────────────────────────
//
// Device-API routes are served under `/api/v2` — the shape every gate test above already exercises. The
// gate normalizes the `/api/vN` prefix before its closed-list checks, so the one ungated set that IS a
// device route, `/api/v2/attest/*`, holds under it. Web/link paths are NOT served under the prefix.

Deno.test("gate: web/link paths are NOT served under /api/v2 (they stay at the root)", async () => {
  const { app: a } = app();
  // Each is served at the ROOT (covered above) but must not resolve under the API prefix. The gate
  // normalizes `/api/v2/join` → `/join` and admits it (ungated), but no route is mounted there → 404 —
  // never the root's 200.
  assertEquals((await a.request("/api/v2/")).status, 404);
  assertEquals((await a.request("/api/v2/join")).status, 404);
  assertEquals((await a.request("/api/v2/.well-known/apple-app-site-association")).status, 404);
});

// ── The attest routes ─────────────────────────────────────────────────────────────────────────────

Deno.test("attest: the challenge route needs no token and writes nothing", async () => {
  const { calls, app: a } = app();
  const res = await a.request("/api/v2/attest/challenge");
  assertEquals(res.status, 200);
  const { challenge } = await res.json() as { challenge: string };
  assert(await challengeIsValid(CONFIG, challenge, NOW));
  assertEquals(calls.length, 0); // the one route a stranger can call cannot grow the bill
});

Deno.test("attest: under v2 a stale challenge is 409, never the 401 that means 'drop your token'", async () => {
  const { calls, app: a } = app();
  const stale = await mintChallenge(CONFIG, NOW - 10 * 60 * 1000);
  const res = await a.request("/api/v2/attest/token", {
    method: "POST",
    headers: V2,
    body: JSON.stringify({
      deviceId: D,
      challenge: stale,
      proof: {
        format: "apple-appattest",
        keyId: SAMPLE.keyIdBase64,
        attestation: SAMPLE.attestationBase64,
      },
    }),
  });
  assertEquals(res.status, 409);
  assertEquals(await res.text(), "stale challenge");
  assertEquals(calls.length, 0);
});

Deno.test("renew: a stale challenge is 409, minting nothing", async () => {
  const stale = await mintChallenge(CONFIG, NOW - 10 * 60 * 1000);
  const { calls, app: a } = app();
  const res = await a.request(`/api/v2/attest/renew`, {
    method: "POST",
    body: JSON.stringify({ deviceId: D, assertion: "AA==", challenge: stale }),
  });
  assertEquals(res.status, 409);
  assertEquals(await res.text(), "stale challenge");
  assertEquals(calls.length, 0);
});

Deno.test("attest: a rejected attestation is 401 naming its reason", async () => {
  const { app: a, lines } = app();
  const res = await a.request("/api/v2/attest/token", {
    method: "POST",
    headers: V2,
    body: JSON.stringify({
      deviceId: D,
      challenge: await mintChallenge(CONFIG, NOW),
      proof: {
        format: "apple-appattest",
        keyId: SAMPLE.keyIdBase64,
        attestation: SAMPLE.attestationBase64,
      },
    }),
  });
  assertEquals(res.status, 401);
  assertEquals(await res.text(), "attestation rejected: device-unverifiable");
  // The precise check is the operator's, on the request's line.
  assert(lines.at(-1)!.includes(' rejected="apple-appattest (device-unverifiable'), lines.at(-1));
});

Deno.test("attest: only the typed proof is taken — the retired flat body, or an unknown format, is a 400", async () => {
  const challenge = await mintChallenge(CONFIG, NOW);
  const flat = {
    deviceId: D,
    keyId: SAMPLE.keyIdBase64,
    attestation: SAMPLE.attestationBase64,
    challenge,
  };
  const unknown = { deviceId: D, challenge, proof: { format: "tpm", attestation: "AA==" } };
  const noChain = { deviceId: D, challenge, proof: { format: "android-key", chain: [] } };
  for (const body of [flat, unknown, noChain]) {
    const { calls, app: a } = app();
    const res = await a.request("/api/v2/attest/token", {
      method: "POST",
      headers: V2,
      body: JSON.stringify(body),
    });
    assertEquals(res.status, 400, JSON.stringify(body));
    assertEquals(calls.length, 0);
  }
});

Deno.test("attest: a rejected attestation mints no token and stores no key", async () => {
  const { calls, app: a } = app();
  const challenge = await mintChallenge(CONFIG, NOW);
  // A real attestation, but for a different app and a different challenge — it must not be accepted.
  const res = await a.request("/api/v2/attest/token", {
    method: "POST",
    body: JSON.stringify({
      deviceId: D,
      challenge,
      proof: {
        format: "apple-appattest",
        keyId: SAMPLE.keyIdBase64,
        attestation: SAMPLE.attestationBase64,
      },
    }),
  });
  assertEquals(res.status, 401);
  assertEquals(calls.filter((c) => c.init.method === "PUT").length, 0); // nothing persisted
});

Deno.test("renew: a device that never attested must attest, not renew", async () => {
  const { app: a, lines } = app(); // no attestation row
  const res = await a.request("/api/v2/attest/renew", {
    method: "POST",
    body: JSON.stringify({
      deviceId: D,
      assertion: "AA==",
      challenge: await mintChallenge(CONFIG, NOW),
    }),
  });
  assertEquals(res.status, 401);
  await res.text();
  assert(lines.at(-1)!.endsWith(" refused=not-attested"), lines.at(-1));
});

Deno.test("renew: an unreadable store is 502, never the 401 that means 'attest again'", async () => {
  // Absence and "could not ask" have DIFFERENT remedies and must not collapse. A 401 sends the device
  // down a full Apple attestation — the throttled path — so a database blink must read as retry-me.
  const failing: Db = { ...DB, execute: () => Promise.reject(new Error("store down")) };
  const { app: a } = app({}, failing);
  const res = await a.request("/api/v2/attest/renew", {
    method: "POST",
    body: JSON.stringify({
      deviceId: D,
      assertion: "AA==",
      challenge: await mintChallenge(CONFIG, NOW),
    }),
  });
  assertEquals(res.status, 502);
});

Deno.test("config: a device with no attestation on file is refused, and nothing is created", async () => {
  // The token verifies — it is ours and unexpired — but the backend holds no attestation for this device.
  // `401` because the remedy is the one a rejected token already has, and the shipped client takes it.
  const db = await emptyStore();
  const { app: a, lines } = app({}, db);
  const res = await a.request(`/api/v2/devices/${D}`, {
    method: "PUT",
    body: JSON.stringify({ pushToken: { kind: "apns", token: "t", env: "sandbox" } }),
    headers: bearer,
  });
  assertEquals(res.status, 401);
  await res.text();
  assert(lines.at(-1)!.endsWith(" refused=not-attested"), lines.at(-1));
  assertEquals((await db.execute(`SELECT * FROM devices`)).rows.length, 0);
  db.close();
});

// ── Leave keeps the device's row ─────────────────────────────────────────

Deno.test("leave: the departing device's record + attestation are RETAINED (no leave-time GC)", async () => {
  // Leaving is non-destructive: it marks the membership `left` and returns 200, touching neither the
  // device's push registration nor its attestation — one row holds both. A fully-orphaned device is collected
  // only by the nightly sweep (capability `event-lifetime`), never by leave — which is what lets a device
  // rejoin, or join a different event, without re-attesting.
  const db = await emptyStore();
  const E2 = "7a3f9c21-0000-4000-8000-0000000000ee";
  await insertEvent(db, {
    eventId: E2,
    name: "x",
    createdAt: "2026-07-01T00:00:00.000Z",
    startsAt: "2026-07-01T00:00:00Z",
    endsAt: "2026-07-31T00:00:00Z",
    openUntil: "2026-07-31T00:00:00Z",
    capacity: 10,
    lifetimeSeconds: 30 * 24 * 60 * 60,
  });
  await db.execute(
    `INSERT INTO memberships (event_id, device_id, state, joined_at) VALUES (?, ?, 'sharing', 'x')`,
    [E2, D],
  );
  await enrolDevice(db, D);

  const calls: Call[] = [];
  const fetchImpl: FetchLike = (url, init) => {
    calls.push({ url, init });
    return Promise.resolve(new Response(null, { status: 200 }));
  };
  const res = await createApp({ config: CONFIG, db, fetch: fetchImpl, now: () => NOW }).request(
    `/api/v2/events/${E2}/devices/${D}?received=false`,
    {
      method: "DELETE",
      headers: { ...V2, authorization: `Bearer ${await mintToken(CONFIG, D, NOW)}` },
    },
  );
  assertEquals(res.status, 200);
  assertEquals(
    (await db.execute(`SELECT state FROM memberships WHERE device_id = ?`, [D])).rows,
    [{ state: "left" }],
  );
  // The record survives — attestation and all, since they are one row …
  assertEquals(
    (await db.execute(`SELECT attest_key FROM devices WHERE device_id = ?`, [D])).rows,
    [{ attest_key: "BASE64KEY" }],
  );
  // … and nothing was deleted from storage either.
  assert(!calls.some((c) => (c.init.method ?? "GET") === "DELETE"));
  db.close();
});

// ── A token acts only for its own device (capability `privacy-security`) ─────────────────────────────
//
// "A genuine app SHALL act only for its own device." The token proves a genuine install, and it names the
// device it was minted for; every route naming a device in its path must refuse any other. Device ids are
// NOT secret — the ungated union lists every member's — so without this binding any genuine install could
// publish, upload, list, leave or re-register a push token as another member.

/** Another genuine install: a valid token, minted for a device that is not {@link D}. */
const INTRUDER = "99999999-0000-4000-8000-000000000009";

/** Every route that names a device in its path. */
const DEVICE_ROUTES: [string, RequestInit][] = [
  [`/api/v2/events/${E}/devices/${D}`, { method: "PUT", headers: V2 }],
  [`/api/v2/events/${E}/devices/${D}`, { method: "DELETE", headers: V2 }],
  [
    `/api/v2/events/${E}/devices/${D}/manifest`,
    { method: "PUT", body: JSON.stringify({ version: 0, final: false, assets: [] }), headers: V2 },
  ],
  [`/api/v2/files/devices/${D}`, { headers: V2 }],
  [`/api/v2/events/${E}/files/devices/${D}`, { headers: V2 }],
  [
    `/api/v2/events/${E}/files/devices/${D}/ASSET1/primary?filename=IMG_0001.HEIC`,
    { method: "PUT", body: "bytes", headers: V2 },
  ],
  [
    `/api/v2/files/devices/${D}/ASSET1/primary?filename=IMG_0001.HEIC`,
    { method: "PUT", body: "bytes", headers: V2 },
  ],
  [
    `/api/v2/devices/${D}`,
    {
      method: "PUT",
      body: JSON.stringify({ pushToken: { kind: "apns", token: "hijack", env: "sandbox" } }),
      headers: V2,
    },
  ],
];

/** A store in which {@link D} is an enrolled, active member with a push token and one shared asset. */
async function victimStore() {
  const db = await emptyStore();
  await insertEvent(db, {
    eventId: E,
    name: "x",
    createdAt: "2026-07-01T00:00:00.000Z",
    startsAt: "2026-07-01T00:00:00Z",
    endsAt: "2026-07-31T00:00:00Z",
    openUntil: "2026-07-31T00:00:00Z",
    capacity: 10,
    lifetimeSeconds: 30 * 24 * 60 * 60,
  });
  await enrolDevice(db, D);
  await db.execute(
    `UPDATE devices SET push_kind = 'apns', push_token = 'victim', push_env = 'sandbox'
                        WHERE device_id = ?`,
    [D],
  );
  await db.execute(
    `INSERT INTO memberships (event_id, device_id, state, joined_at) VALUES (?, ?, 'sharing', 'x')`,
    [E, D],
  );
  await db.execute(
    `INSERT INTO event_assets (event_id, device_id, asset_id, creation_date, roles)
     VALUES (?, ?, 'ASSET1', '2026-07-02T00:00:00Z', '["primary"]')`,
    [E, D],
  );
  return db;
}

/** Every row the device routes can write, so "nothing changed" is one comparison. */
async function snapshot(db: Db) {
  const all = async (sql: string) => (await db.execute(sql)).rows;
  return {
    events: await all(`SELECT * FROM events ORDER BY id`),
    memberships: await all(`SELECT * FROM memberships ORDER BY event_id, device_id`),
    assets: await all(`SELECT * FROM event_assets ORDER BY event_id, device_id, asset_id`),
    resources: await all(`SELECT * FROM resources ORDER BY device_id, asset_id, role`),
    devices: await all(`SELECT * FROM devices ORDER BY device_id`),
  };
}

// @Verifies(spec = "privacy-security", requirement = "Only a genuine SnapSync app can change an event", scenario = "One member's app tries to withdraw another member's photos")
Deno.test("binding: EVERY route naming a device refuses another device's token 403, writing nothing", async () => {
  const intruder = { authorization: `Bearer ${await mintToken(CONFIG, INTRUDER, NOW)}` };
  for (const [path, init] of DEVICE_ROUTES) {
    const db = await victimStore();
    const before = await snapshot(db);
    const { calls, app: a } = app({}, db);
    const res = await a.request(path, { ...init, headers: { ...init.headers, ...intruder } });
    const what = `${init.method ?? "GET"} ${path}`;
    assertEquals(res.status, 403, `${what} let another device's token act for ${D}`);
    assertEquals(calls.length, 0, `${what} reached storage for another device`);
    assertEquals(await snapshot(db), before, `${what} wrote for another device`);
    db.close();
  }
});

Deno.test("binding: 403, never the 401 that makes the client drop a valid token and re-attest", async () => {
  // The intruder's credential is genuine; re-attesting would mint the same answer forever.
  const db = await victimStore();
  const { app: a } = app({}, db);
  const res = await a.request(`/api/v2/files/devices/${D}`, {
    headers: { ...V2, authorization: `Bearer ${await mintToken(CONFIG, INTRUDER, NOW)}` },
  });
  assertEquals(res.status, 403);
  db.close();
});

Deno.test("binding: the device's OWN token passes every one of those routes", async () => {
  for (const [path, init] of DEVICE_ROUTES) {
    const db = await victimStore();
    const { app: a } = app({}, db);
    const res = await a.request(path, { ...init, headers: { ...init.headers, ...bearer } });
    assert(res.status !== 403, `${init.method ?? "GET"} ${path} refused the device's own token`);
    assert(res.status < 400, `${init.method ?? "GET"} ${path} → ${res.status} for its own device`);
    db.close();
  }
});

Deno.test("binding: a percent-encoded device id is bound as the router decodes it", async () => {
  // The route acts on the DECODED id, so the binding must judge that one: a raw-path matcher would see
  // `%31…`, find no device to bind, and let the router decode it into the victim's id.
  const encoded = `%31${D.slice(1)}`;
  const db = await victimStore();
  const before = await snapshot(db);
  const { app: a } = app({}, db);
  const hijack = await a.request(`/api/v2/devices/${encoded}`, {
    method: "PUT",
    body: JSON.stringify({ pushToken: { kind: "apns", token: "hijack", env: "sandbox" } }),
    headers: { ...V2, authorization: `Bearer ${await mintToken(CONFIG, INTRUDER, NOW)}` },
  });
  assertEquals(hijack.status, 403);
  assertEquals(await snapshot(db), before);
  db.close();
});

Deno.test("binding: a route naming no device is unaffected — any member may read the union or rename", async () => {
  const db = await victimStore();
  const { app: a } = app({}, db);
  const intruder = { authorization: `Bearer ${await mintToken(CONFIG, INTRUDER, NOW)}` };
  assertEquals(
    (await a.request(`/api/v2/events/${E}`, {
      method: "PATCH",
      body: JSON.stringify({ name: "renamed" }),
      headers: { ...V2, ...intruder },
    })).status,
    200,
  );
  assertEquals((await a.request(`/api/v2/events/${E}/files`, { headers: V2 })).status, 200);
  db.close();
});
