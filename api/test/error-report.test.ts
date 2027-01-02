// The backend's failure reports (`src/error-report.ts`; capability `privacy-security`, "The service reports
// its own failures to the operator"): an exception no route caught reaches the error tracker carrying the
// request and its tags — never the requester's address — and the request's line carries only its id.
//
// The SDK is global to the process, so this file starts it once, over a transport that keeps what would
// have been sent.

import { assert, assertEquals, assertMatch } from "@std/assert";
import * as Sentry from "@sentry/deno";
import { Hono } from "hono";
import { startErrorReporting, withoutAddress } from "../src/error-report.ts";
import { errorHandler, requestLogMiddleware } from "../src/request-log.ts";
import { lineSink } from "./support/harness.ts";

type Sent = {
  event_id?: string;
  tags?: Record<string, string>;
  request?: Sentry.Event["request"];
  breadcrumbs?: Sentry.Breadcrumb[];
  exception?: Sentry.Event["exception"];
  user?: Sentry.User;
  sdk?: Sentry.SdkInfo;
};
const sent: Sent[] = [];
/** Every item that left, by type, an event or not. */
const itemTypes: string[] = [];

/** The outbound calls as they would have left, seen below the SDK's own wrapper, which it puts on at start. */
const outbound: Request[] = [];
globalThis.fetch = (input, init) => {
  outbound.push(new Request(input, init));
  return Promise.reject(new TypeError("no network in the tests"));
};

const reporter = startErrorReporting({
  dsn: "https://public@ingest.invalid/1",
  release: "test-sha",
  environment: "test",
  transport: (options) =>
    Sentry.createTransport(options, (request) => {
      const text = typeof request.body === "string"
        ? request.body
        : new TextDecoder().decode(request.body);
      const lines = text.split("\n");
      for (let i = 1; i < lines.length; i += 2) {
        if (!lines[i]) continue;
        const { type } = JSON.parse(lines[i]);
        itemTypes.push(type);
        if (type === "event") sent.push(JSON.parse(lines[i + 1]));
      }
      return Promise.resolve({ statusCode: 200 });
    }),
});

function reporting(build: (app: Hono) => void) {
  const lines: string[] = [];
  const app = new Hono();
  app.use("*", requestLogMiddleware({ sink: lineSink(lines), around: reporter.around }));
  app.onError(errorHandler(reporter.report));
  build(app);
  return { app, lines };
}

// @Verifies(spec = "privacy-security", requirement = "A failure while serving a visitor is reported without their address", scenario = "The service fails while serving a visitor")
// The report carries the request without the visitor's address (withoutAddress below).
// @Verifies(spec = "privacy-security", requirement = "The service reports its own failures to the operator", scenario = "The service fails while a member's app uploads a photo")
Deno.test("report → a throw reaches the tracker with its tags and the request; the line carries only its id", async () => {
  sent.length = 0;
  const { app, lines } = reporting((a) =>
    a.get("/events/:eventId/boom", () => {
      throw new TypeError("x is undefined");
    })
  );
  const res = await app.request("/events/E1/boom?page=1", {
    headers: {
      "x-snapsync-app-version": "0.14",
      "user-agent": "SnapSync/0.14",
      "x-forwarded-for": "203.0.113.7",
      "cdn-requestcountrycode": "DE",
    },
  });
  assertEquals(res.status, 500);
  assertEquals(await res.text(), "Internal Server Error");
  assertEquals(sent.length, 1);
  const event = sent[0];
  assertEquals(event.exception?.values?.[0].type, "TypeError");
  assertEquals(event.tags?.platform, "api");
  assertEquals(event.tags?.route, "/events/:eventId/boom");
  assertEquals(event.tags?.v, "0.14");
  assertMatch(event.tags?.reqid ?? "", /^[0-9a-f]{6}$/);
  assertEquals(event.request?.url, "http://localhost/events/E1/boom?page=1");
  // The request's details are kept — the browser or app, the country — but never the address.
  const headers = event.request?.headers ?? {};
  assertEquals(headers["user-agent"], "SnapSync/0.14");
  assertEquals(headers["cdn-requestcountrycode"], "DE");
  assertEquals(headers["x-forwarded-for"], undefined);
  assertEquals(event.user?.ip_address, undefined);
  // The line: its reqid is the event's, and the event's id is all it says about the failure.
  assertEquals(lines.length, 1);
  assert(lines[0].includes(`[${event.tags?.reqid}]`), lines[0]);
  assert(lines[0].endsWith(` bugsink=${event.event_id}`), lines[0]);
  assert(!lines[0].includes("errors="), lines[0]);
});

Deno.test("report → a refusal is an answer, not a failure: nothing is reported", async () => {
  sent.length = 0;
  const { Refusal } = await import("../src/refusal.ts");
  const { app } = reporting((a) =>
    a.get("/r", () => {
      throw new Refusal(502, "upstream error", {
        fault: { tag: "upstream", detail: "store: down" },
      });
    })
  );
  const res = await app.request("/r");
  assertEquals(res.status, 502);
  await res.text();
  assertEquals(sent.length, 0);
});

Deno.test("report → concurrent requests each carry only their own outbound calls", async () => {
  sent.length = 0;
  const { app } = reporting((a) =>
    a.get("/fetch-then-throw", async (c) => {
      const n = c.req.query("n");
      // No network in the tests: the call fails, and is still a breadcrumb of THIS request.
      await fetch(`https://example.invalid/?n=${n}`).catch(() => {});
      await new Promise((r) => setTimeout(r, 30));
      throw new Error(`boom ${n}`);
    })
  );
  await Promise.all([app.request("/fetch-then-throw?n=A"), app.request("/fetch-then-throw?n=B")]);
  assertEquals(sent.length, 2);
  for (const event of sent) {
    const n = event.exception?.values?.[0].value?.slice(-1);
    const calls = (event.breadcrumbs ?? []).filter((b) => b.category === "fetch").map((b) => [
      b.data?.url,
      b.data?.["url.query"],
    ]);
    assertEquals(calls, [["https://example.invalid/", `n=${n}`]]);
  }
});

// @sentry/deno 11 would by default send the request's body and session counts, and add trace headers to outbound calls.
Deno.test("report → one event and nothing beside it: no body, no token, no session, nothing added to outbound calls", async () => {
  sent.length = 0;
  itemTypes.length = 0;
  outbound.length = 0;
  const { app } = reporting((a) => {
    a.get("/fine", (c) => c.text("ok"));
    a.post("/boom", async (c) => {
      await c.req.text();
      await fetch("https://example.invalid/up", {
        method: "POST",
        body: "outbound-body",
        headers: { authorization: "AWS4 outbound-secret" },
      }).catch(() => {});
      throw new Error("boom");
    });
  });
  await app.request("/fine");
  await app.request("/boom", {
    method: "POST",
    body: "inbound-body",
    headers: { authorization: "Bearer inbound-secret", cookie: "c=inbound-cookie" },
  });
  await Sentry.flush(1000);
  assertEquals(itemTypes, ["event"]);
  const { exception, ...rest } = sent[0];
  // The stack's source context quotes this very file, so it is left out of the search.
  const everything = JSON.stringify(rest) + exception?.values?.map((v) => v.value).join();
  for (
    const kept of [
      "inbound-body",
      "inbound-secret",
      "inbound-cookie",
      "outbound-body",
      "outbound-secret",
    ]
  ) {
    assert(!everything.includes(kept), `${kept} was sent: ${everything}`);
  }
  assertEquals(outbound.length, 1);
  assertEquals([...outbound[0].headers.keys()], ["authorization", "content-type"]);
  // What may add to a report, by name: bodies and sessions come from integrations that must not be in here.
  assertEquals(sent[0].sdk?.integrations, [
    "EventFilters",
    "FunctionToString",
    "LinkedErrors",
    "Dedupe",
    "RequestData",
    "Breadcrumbs",
    "Console",
    "Fetch",
    "DenoContext",
    "ContextLines",
    "NormalizePaths",
    "GlobalHandlers",
    "SpanStreaming", // the SDK's own, for spans; none is ever recorded, since no sample rate is set
  ]);
});

// @Verifies(spec = "privacy-security", requirement = "A service failure report holds no address and no encrypted event's name", scenario = "The requester's address is never sent")
Deno.test("withoutAddress → strips every address-bearing header and the user's address", () => {
  const event = withoutAddress<Sentry.Event>({
    user: { id: "u", ip_address: "203.0.113.7" },
    request: {
      headers: { "X-Real-IP": "203.0.113.7", "Forwarded": "for=203.0.113.7", "accept": "*/*" },
    },
  });
  assertEquals(event.user, { id: "u" });
  assertEquals(event.request?.headers, { accept: "*/*" });
});

// @Verifies(spec = "privacy-security", requirement = "A service failure report holds no address and no encrypted event's name", scenario = "A failing preview carries no event name")
// The invite's preview name rides the page request's URL; neither the report nor the request's line keeps it.
Deno.test("report → a failing page request carries the event, never the invite's preview name", async () => {
  sent.length = 0;
  const { app, lines } = reporting((a) =>
    a.get("/join/:eventId", () => {
      throw new TypeError("render failed");
    })
  );
  const name = encodeURIComponent("Ana's 30th");
  await app.request(`/join/E1?n=${name}&v=2`);
  assertEquals(sent.length, 1);
  const event = sent[0];
  assertEquals(event.request?.url, "http://localhost/join/E1?v=2", "the event's identifier stays");
  // The request as reported, and the line — not the whole event, whose source context quotes this very file.
  const everything = JSON.stringify(event.request) + JSON.stringify(event.tags) + lines.join("\n");
  assert(!everything.includes("Ana") && !everything.includes(name), everything);
});

Deno.test("withoutAddress → strips the preview name from wherever the SDK copied the URL", () => {
  const event = withoutAddress<Sentry.Event>({
    request: { url: "https://x.example/join/E1?n=Secret&v=2", query_string: "n=Secret&v=2" },
  });
  assertEquals(event.request?.url, "https://x.example/join/E1?v=2");
  assertEquals(event.request?.query_string, "v=2");
  const pairs = withoutAddress<Sentry.Event>({
    request: { query_string: [["n", "Secret"], ["v", "2"]] },
  });
  assertEquals(pairs.request?.query_string, [["v", "2"]]);
});
