plugins {
    // A core layer (`snapsync.layer`): targets, the shared test dependencies.
    id("snapsync.layer")
    // The deployment's values compiled in (`LINK_ORIGIN`).
    id("snapsync.deployment")
}

// The core's `format` module (`docs/patterns.md`, "Formats live at the boundary"): the text a value takes on the wire
// and in a store, written once per format — a timestamp's canonical text, an invite link's, an event key's. It holds
// formats and nothing else, so a zone that needs one gains no other reach: a dependency on it hands over no DTO, no
// port and no store. It depends on the domain only, for the values it spells.

// The invite link's origin, generated from the RESOLVED DEPLOYMENT (`docs/deployment.md`) by `snapsync.deployment`, so
// the app, the backend, the iOS project and the site all derive it from one declared value rather than each holding a
// copy.
deployment {
    generateLinkOrigin(packageName = "app.snapsync.format")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(project(":core:domain"))
            // A timestamp's calendar fields in UTC.
            implementation(libs.kotlinx.datetime)
            // The fragment form's JSON payload, read as a tree.
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

// Coverage (`docs/architecture.md`, "Coverage").
coverage {
    unit()
    // At the goal in phase 44: damaged invites, unusual photo ids, a damaged 0.4 file over an update.
    // → 92/79 when the data layer's own texts moved in ("data and entry points decide nothing"): the legacy album,
    // manifest and leave files, a transfer's tag, a token's expiry. Their damaged spellings
    // were the data suites' while they stood in `:core:data`, and are this module's own now (`LegacyRecordsTextTest`,
    // `StagedTransferTextTest`): no member's day writes one. No test was lost, and `:core:data`, which
    // they left, rose to 93/77. Measured 92.96 / 79.41 %.
    // → 94/82 when an Android proof crossed as its certificates, and the DER splitting went (phase 49). Measured
    // 94.47 / 82.19 %, four runs.
    integration(instructions = 94, branches = 82)
}
