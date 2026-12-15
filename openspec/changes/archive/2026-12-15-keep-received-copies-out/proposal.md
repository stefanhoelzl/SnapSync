# Proposal

## Why

A received photo can come back into the event as the receiver's own. On 2026-12-13 a Samsung A54 (Android 16) uploaded
`IMG_8201.snapsync-q7eqrqa2qe.HEIC` into event `a083e810…`. That is the photo it had received from an iPhone the
evening before: same bytes, same capture time, same SnapSync mark. The photographer then received their own photo
back, and a third member received it a second time.

Echo suppression knows a received photo only by the library id it was given at import. Some time after the import,
the phone's library held the same file under a new id: a copy, a move, a restore from the gallery's recycle bin, or a
media-database rebuild (the server log cannot say which). Nothing connected the new id to the received photo. Its
filename still carried the SnapSync mark, which says exactly which received photo it is. But the mark is read only
when a member joins after a reinstall, and only for photos not yet received. Deciding what a member shares never
reads it (`mark-received-photos`, D6 and its non-goal).

`receiving-photos` promises a received photo is "never" shared back. It lists two accepted gaps, and this is neither.
`android-sharing` accepted the risk in its design ("MediaStore identity changes … Accepted and rare"), but the
contract never did. The other members experience it as their own photo sent back to them, which the capability
promises never happens.

## What Changes

- **A copy of a received photo is not shared back.** A photo in the member's library whose filename carries the
  SnapSync mark of a photo this device received is not shared as theirs, whatever library id it has. This holds on
  both platforms and under full and limited access. It does not matter how the copy came about: a gallery copy or
  move, a restore from the recycle bin, or the library being rebuilt.
- **Only marks of this device's own received photos count.** A marked photo that reaches the member any other way
  (AirDrop, a messenger) is still shared when in doubt, as `photo-sharing` requires. The exception is a photo that
  is the same shared photo this device also received.
- **A copy already shared is withdrawn.** A copy that an earlier build uploaded leaves the member's contribution once
  the new build reads it. It is withdrawn from the event the way any withdrawn photo is, and members who received it
  keep their copy.
- **New accepted gap, stated:** a copy whose filename lost the mark (renamed, or rebuilt by an export or an edit
  that drops the original name) is still shared back. Nothing identifies it any more.

## Capabilities

### New Capabilities

(none)

### Modified Capabilities

- `receiving-photos`: "Received photos are never shared back" covers a received photo the library holds again under
  a new identity, and states the mark-lost copy as an accepted gap.

## Impact

- **Domain:** the received-photo mark becomes an asset fact. Echo suppression judges a photo by its library id or by
  its mark's token against the tokens of this device's received photos. It stays one rule of the one selection
  policy. This reverses `mark-received-photos` D6 ("`SelectionPolicy` stays facts-only" and the non-goal "a
  filename-based selection rule"). The reversal is scoped to this device's own received refs, so that record's
  AirDrop reasoning still holds.
- **Data:** the received-photos read answers the handles plus the tokens of every received ref that holds or held a
  library photo. The tokens are computed from the download store's keys, so the download store has no schema change.
  The ledger gets a migration: a per-asset mark record, so an iPhone under full access reads a photo's name once
  and never again.
- **Ports:** a library asset's facts may carry its primary resource's filename when the platform holds it with the
  facts. Android does (`DISPLAY_NAME`), as does a selection on either platform. An iPhone's library read does not,
  and its names are resolved through the mark record.
- **Android adapter:** the facts read reports `DISPLAY_NAME`, which it already queries.
- **iOS adapter:** no change to the facts read. The mark record's fill uses the existing batched resource read.
- **No backend, manifest, wire or download-store change.**
