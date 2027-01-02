plugins {
    // A core layer (`snapsync.layer`): targets, the shared test dependencies.
    id("snapsync.layer")
    // The deployment's product limits, generated as source (`EventWindow`).
    id("snapsync.deployment")
}

// The core's `domain` layer (`docs/architecture.md`, "The core and its layers"): values and pure policy, packaged by
// concept — time, event, sharing, upload, receiving and the rest. It depends on nothing — no project module, no
// library — so every I/O, every port and every format is unresolvable here; `DomainPurity` holds what the standard
// library still allows.

deployment {
    generateEventWindow(packageName = "app.snapsync.domain.event")
}

kotlin {
    sourceSets {
        commonTest.dependencies {
            // Fixture ids: `testEventId("E1")`.
            implementation(project(":test:ids"))
        }
    }
}

// Coverage (`docs/architecture.md`, "Coverage").
coverage {
    unit()
    integration()
}
