// The backend's failure reports (decision record `changes/api-request-log`, D4): an exception no route caught is reported to the
// operator's error tracker — the Bugsink instance the apps report to, through the Sentry protocol — with its
// stack, the request as it arrived (URL and headers), the outbound calls the request made, and the tags that
// tie it to the request's log line. The line itself carries only the report's id (`bugsink=`).
//
// ONLY THE DEPLOYED SERVICE REPORTS. `main.ts` starts this only when the bundle carries a DSN, which the
// resolver renders for `prod` and `maintenance` alone; a dev rig, the ephemeral test backend and the tests
// compose `createApp` with no reporter and report nothing.
//
// Measured on Bunny Edge Scripting before it was adopted (2026-10-07, the decision record's D4): a capture
// and its flush complete inside the request, the per-request isolation keeps concurrent requests'
// breadcrumbs apart under `Bunny.v1.serve`, and a floating rejection is captured without stopping the
// script.

import * as Sentry from "@sentry/deno";
import type { Context } from "hono";
import type { RequestLogOptions } from "./request-log.ts";
import { APP_VERSION_HEADER } from "./version.ts";
import { PREVIEW_NAME_PARAM, withoutPreviewName } from "./preview-name.ts";

/** How long a 500 waits for its report to leave — the isolate may freeze once the response is out. */
const FLUSH_MS = 2000;

/**
 * Headers that would carry the requester's network address. None was observed on bunny (the probe of
 * 2026-10-07 saw no address at all), but the promise never to send one must not rest on bunny never
 * adding one.
 */
const ADDRESS_HEADERS = new Set([
  "x-forwarded-for",
  "x-real-ip",
  "forwarded",
  "true-client-ip",
  "cf-connecting-ip",
  "cdn-clientip",
  "cdn-client-ip",
  "fastly-client-ip",
]);

/** What `createApp` reports through. */
export type ErrorReporter = {
  /** Runs one request inside its own reporting scope, tagged with its `reqid`. */
  around: NonNullable<RequestLogOptions["around"]>;
  /** Report `e`, raised while serving `c`; answers the report's id once it has left (or timed out). */
  report: (e: Error, c: Context) => Promise<string>;
};

export type ReporterOptions = {
  dsn: string;
  release: string;
  environment: string;
  /** A transport for tests; the SDK's own `fetch` transport otherwise. */
  transport?: Sentry.DenoOptions["transport"];
};

/**
 * Remove anything that could carry the requester's address from an outgoing event — and the invite's preview name,
 * an encrypted event's name the service keeps nowhere (`preview-name.ts`), from wherever the SDK copied the URL.
 */
export function withoutAddress<E extends Sentry.Event>(event: E): E {
  if (event.user) delete event.user.ip_address;
  const request = event.request;
  const headers = request?.headers;
  if (headers) {
    for (const name of Object.keys(headers)) {
      if (ADDRESS_HEADERS.has(name.toLowerCase())) delete headers[name];
    }
  }
  if (request?.url) request.url = withoutPreviewName(request.url);
  if (typeof request?.query_string === "string") {
    const query = new URLSearchParams(request.query_string);
    query.delete(PREVIEW_NAME_PARAM);
    request.query_string = query.toString();
  } else if (request?.query_string && typeof request.query_string === "object") {
    const entries = Array.isArray(request.query_string)
      ? request.query_string
      : Object.entries(request.query_string);
    request.query_string = entries.filter(([name]) => name !== PREVIEW_NAME_PARAM) as [
      string,
      string,
    ][];
  }
  return event;
}

/**
 * The reporter a deployment starts (`main.ts`): none when its bundle carries no reporting address. The resolver
 * renders one for the deployed `prod` and `maintenance` bundles alone, so a development or test copy reports nothing.
 */
export function reporterFor(
  dsn: string,
  options: Omit<ReporterOptions, "dsn">,
): ErrorReporter | undefined {
  return dsn ? startErrorReporting({ ...options, dsn }) : undefined;
}

/**
 * What a report is built from, NAMED rather than taken from the SDK's defaults: an SDK upgrade adds to those (11.0 added
 * request bodies, session counts and trace headers on outbound calls), and what leaves here must only ever grow on purpose.
 */
const integrations = () => [
  Sentry.eventFiltersIntegration(),
  Sentry.functionToStringIntegration(),
  Sentry.linkedErrorsIntegration(),
  Sentry.dedupeIntegration(),
  Sentry.requestDataIntegration(),
  Sentry.breadcrumbsIntegration(),
  Sentry.consoleIntegration(),
  // The outbound calls as breadcrumbs, and nothing added to the calls themselves: they go to Apple, Google and bunny.
  Sentry.fetchIntegration({ tracePropagation: false }),
  Sentry.denoContextIntegration(),
  Sentry.contextLinesIntegration(),
  Sentry.normalizePathsIntegration(),
  Sentry.globalHandlersIntegration(),
];

/** Start reporting for this process. Named integrations, no tracing. */
export function startErrorReporting(options: ReporterOptions): ErrorReporter {
  Sentry.initWithoutDefaultIntegrations({
    dsn: options.dsn,
    release: options.release,
    environment: options.environment,
    ...(options.transport ? { transport: options.transport } : {}),
    initialScope: { tags: { platform: "api" } },
    integrations: integrations(),
    // The SDK collects all three unless told not to. Headers whose name says they hold a secret, the device's
    // bearer token among them, it replaces with "[Filtered]" by itself.
    dataCollection: { userInfo: false, cookies: false, httpBodies: [] },
    attachStacktrace: false,
    sendClientReports: false,
    enableOpenTelemetrySetup: false,
    enableRuntimeChannelInjection: false,
    beforeSend: (event) => withoutAddress(event),
  });
  return {
    around: (reqid, c, run) =>
      Sentry.withIsolationScope(async (scope) => {
        scope.setTag("reqid", reqid);
        scope.setTag("v", c.req.header(APP_VERSION_HEADER) ?? "-");
        // The request as it arrived, whichever server the runtime handed it to: the SDK fills it in only
        // for a `Deno.serve` it instrumented itself.
        scope.setSDKProcessingMetadata({
          normalizedRequest: {
            url: withoutPreviewName(c.req.url),
            method: c.req.method,
            headers: Object.fromEntries(c.req.raw.headers),
          },
        });
        await run();
      }),
    report: async (e, c) => {
      const id = Sentry.withScope((scope) => {
        scope.setTag("route", c.req.routePath);
        return Sentry.captureException(e);
      });
      await Sentry.flush(FLUSH_MS);
      return id;
    },
  };
}
