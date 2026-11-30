# Tasks

## 1. One open-until formula

- [x] 1.1 Change `CutoffFormatter.openFor(days)` to `openFor(days, end: LocalDateTime)` = `max(end, now) + days` in
  instants (design D2); move the sheet's caller to it. Verify with new `CutoffFormatterWindowTest` cases: an end ahead
  counts from the end, an end past counts from now, and 30 days across a DST change stays within the service's bound
- [x] 1.2 Reword `KEEP_OPEN_DAYS`' KDoc as the one list both the row and the sheet offer; verify `./gradlew
  :core:presentation:jvmTest` passes

## 2. The draft and the create flow

- [x] 2.1 Add `keepOpenDays: Int?` to `CreateDraft` (`null` = when it ends), reset by `fresh`, untouched by `choose`
  and `followNow` (D1). Verify in `CreateDraftTest` / `CreateDraftSessionTest`: a long absence resets it, a short one
  keeps it, setting it does not freeze the start (`CreateFormClockTest`)
- [x] 2.2 Add `UiIntent.KeepOpenChoose(days: Int?)` in `:ui:state` and `CreateFlow.onKeepOpenChoose`, inert for days
  outside `KEEP_OPEN_DAYS`; wire it in `UiIntents`. Verify `UiIntentSerializationTest` and `UiIntentVocabularyTest`
  cover it, and `UiContract` lists it
- [x] 2.3 `onConfirm` asks the sheet only when the end is past **and** `keepOpenDays == null`; otherwise it creates
  with `keepOpenDays?.let { openFor(it, end) }`. The sheet's answer does not write `keepOpenDays` (D3). Verify with
  `CreateFlowTest` cases: a future range with 7 days creates at once with end + 7 d; a past range with 7 days creates
  at once with now + 7 d and no sheet; a past range at "when it ends" asks; a failed create keeps the row and a
  retry from the sheet asks again

## 3. The form's row and hint

- [x] 3.1 `CreateForm` gains `keepOpenRow` (chosen days + choices); `KeepOpenChoice.until` becomes nullable, `null`
  while the end time is not set (D4); `ScreenModel.create` fills it via `openFor(days, end)`. Verify in a presentation
  test: an end of 11 Oct shows 12/18/25 Oct and 10 Nov; no end shows no days; moving the last day moves the days and
  keeps the choice
- [x] 3.2 Draw the row in `CreateEventScreen` below the range picker with a single-choice control from
  `:ui:components` (reuse the existing one if it fits, else add one there), and the hint line while a number of days
  is chosen. Strings in `:ui:screens` `values/` and `values-de/` per `metadata/messaging.md`; the hint must not
  promise deletion on the day. Verify with `ui/screens` `CreateFlowTest` (row present, hint only when chosen,
  intent dispatched) and a `ui-harness` capture of both states
- [x] 3.3 Run `./gradlew nativeStrings` if any OS-shown text changed (none expected) and verify the tree is clean

## 4. The joined screen line

- [x] 4.1 Reword `ScreenModel.joinableUntil`'s KDoc to "an event whose open-until date lies past its end" (D5) and
  add a `JoinedLayerTest` case: an event created before its range with open-until = end + 7 d shows the line before
  and after the end, and not once the day has passed

## 5. Test equipment

- [x] 5.1 `Taps.create(…, keepOpenDays: Int? = null)` taps `KeepOpenChoose` before `ConfirmCreate` when given (D6),
  `openUntilDays` still answers the sheet; `createAgain` and `WorldInspectorController` keep answering the sheet.
  Verify `BackDatedEventIntegrationTest`, `CreateEventIntegrationTest`, `CreateFaultIntegrationTest` and
  `LateJoinIntegrationTest` pass, the sheet path still exercised explicitly
- [x] 5.2 Add an integration test: a host creates a future event choosing 7 days, every member is done after the end,
  the event is not deleted before the open-until date, and a guest joining in between receives everyone's photos;
  the joined screen shows "guests can join until". Verify it passes under `./gradlew :test:integration:test`

## 6. Docs and context

- [x] 6.1 Update `openspec/config.yaml` `context:` — the app offers 1/7/14/30 days for every event, the sheet only
  for an event already over left at "when it ends"; cite this change. Verify `grep -n "only for an event created
  after its end" openspec/config.yaml` prints nothing
- [x] 6.2 Check `docs/architecture.md` and `docs/testing.md` for "back-dated only" wording of the open-until choice
  and fix any found; verify by grep

## 7. The storage cap (api)

- [x] 7.1 Add `eventStorageMaxSeconds` (60 days) to `deployments/components/policy.json` and the api's config beside
  `eventWindowMaxSeconds`, read live, not stamped (D7). Verify `api/test/config.test.ts` covers it
- [x] 7.2 `deleteByMs` in `api/src/lifecycle.ts` takes the minimum of `max(createdAt, openUntil) + lifetimeSeconds`
  and `max(createdAt, startsAt) + eventStorageMaxSeconds`; `deletesAt` and the sweep's DROP verdict follow through it.
  Verify with `api/test` cases (`deno task test`): a default event and a back-dated one keep today's delete-by; a
  30-day event kept open 30 days is dropped at start + 60 d; an event created ahead of its start counts from the
  start — the sweep case carrying `@Verifies` for "A month-long event kept open a month" and "The latest day"
- [x] 7.3 The mock backend (`adapter/generic/mock/.../BackendRouter.kt`, `deletesAt`) derives the same minimum, and
  stamps a minted event's `createdAt` from its clock (whole seconds) as the real route does, instead of one fixed
  instant — the cap counts from the creation, so a fixed stamp would serve deadlines the api never would. Verify with
  the mock's tests, the integration suite and 7.4
- [x] 7.4 A backend contract clause, run against the mock and the real api alike: a 30-day event ahead, kept open 30
  days past its end, is answered a `deletesAt` of its start + 60 d (stronger than an integration test: it proves the
  two derive the same instant). Verify `BackendContractBindingTest` and `LiveEdgeContractsTest` pass
- [x] 7.5 `docs/architecture.md` (the bounds paragraph and the `GET /events` row) and `docs/deployment.md` (the sweep's
  event phase) state the minimum; `openspec/config.yaml`'s mission line "the stamped lifetime (30 days from
  max(createdAt, openUntil)) stays the latest" names both caps. Verify by grep that no doc states the delete-by as
  `max(createdAt, openUntil) + lifetime` alone

## 8. Integration

- [x] 8.1 `./gradlew build` green with `deno` on PATH, and `./gradlew compileIosMainKotlinMetadata` green; the
  generated `architecture/` tree committed if the build changed it
