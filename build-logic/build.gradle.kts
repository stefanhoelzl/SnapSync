plugins {
    `kotlin-dsl`
}

// The plugin's classes load into the Gradle daemon, so they target the daemon's JVM (21), not the app's `jdk`.
kotlin {
    jvmToolchain(21)
}

dependencies {
    // compileOnly, deliberately: the plugin runs against the ONE Kotlin Gradle Plugin the root build already loaded
    // (`apply false` there). A second KGP on this build's runtime classpath would load on its own classloader, and
    // the Apple targets' global build services then fail to cast across the two — the failure the root's comment
    // records.
    compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    // compileOnly for the same reason: the Android target is configured through the ONE AGP the root build loaded.
    compileOnly(libs.android.gradle)
    // compileOnly for the same reason: `snapsync.coverage` configures the ONE Kover plugin the root build loaded.
    compileOnly("org.jetbrains.kotlinx:kover-gradle-plugin:${libs.versions.kover.get()}")
    // compileOnly for the same reason: the integration measurement reads the suite's binary report through Kover's
    // report library, which the ONE Kover plugin brings onto the root build's classpath (its runtime dependency).
    compileOnly("org.jetbrains.kotlinx:kover-features-jvm:${libs.versions.kover.get()}")
    // compileOnly for the same reason: `snapsync.quality` registers tasks of the ONE detekt plugin the root
    // loaded.
    compileOnly(libs.detekt.gradle)
    // compileOnly for the same reason: `snapsync.conventions` configures the ONE dependency-analysis plugin the root
    // loaded.
    compileOnly(libs.dependency.analysis.gradle)
    // The zero coverage gate reads a module's compiled classes to recognise compiler glue by its bytecode shape
    // (`ComposeGlue`, `SerializationGlue`, `InvalidProgramStateGlue`). An ordinary dependency: nothing else on this
    // classpath loads ASM under its own name.
    implementation(libs.asm.tree)
    // The wire's route generator (`snapsync.wire`) is compiled against these but never loads them on this classpath:
    // it runs in a Gradle worker under PROCESS ISOLATION, over the `wireGenerator` configuration of the module applying
    // the plugin, so swagger-parser's Jackson and Guava never meet the ones AGP and KGP brought.
    compileOnly(libs.swagger.parser.v3)
    compileOnly(libs.kotlinpoet)
    testImplementation(libs.swagger.parser.v3)
    testImplementation(libs.kotlinpoet)
    // The zero coverage gate's judgement (`CoverageZero`) is pure and tested here; the root build's `check` runs these.
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

gradlePlugin {
    plugins {
        register("targets") {
            id = "snapsync.targets"
            implementationClass = "app.snapsync.buildlogic.TargetsPlugin"
        }
        register("android") {
            id = "snapsync.android"
            implementationClass = "app.snapsync.buildlogic.AndroidTargetPlugin"
        }
        register("native-strings") {
            id = "snapsync.native-strings"
            implementationClass = "app.snapsync.buildlogic.NativeStringsPlugin"
        }
        register("coverage") {
            id = "snapsync.coverage"
            implementationClass = "app.snapsync.buildlogic.CoveragePlugin"
        }
        register("simulatorTestOutput") {
            id = "snapsync.simulator-test-output"
            implementationClass = "app.snapsync.buildlogic.SimulatorTestOutputPlugin"
        }
        register("rig") {
            id = "snapsync.rig"
            implementationClass = "app.snapsync.buildlogic.RigPlugin"
        }
        register("iosRigSources") {
            id = "snapsync.ios-rig-sources"
            implementationClass = "app.snapsync.buildlogic.IosRigSourcesPlugin"
        }
        register("transferFixture") {
            id = "snapsync.transfer-fixture"
            implementationClass = "app.snapsync.buildlogic.TransferFixturePlugin"
        }
        register("wire") {
            id = "snapsync.wire"
            implementationClass = "app.snapsync.buildlogic.wire.WirePlugin"
        }
        register("conventions") {
            id = "snapsync.conventions"
            implementationClass = "app.snapsync.buildlogic.ConventionsPlugin"
        }
        register("diagrams") {
            id = "snapsync.diagrams"
            implementationClass = "app.snapsync.buildlogic.diagrams.DiagramsPlugin"
        }
        register("archiveNames") {
            id = "snapsync.archive-names"
            implementationClass = "app.snapsync.buildlogic.ArchiveNamesPlugin"
        }
        register("layer") {
            id = "snapsync.layer"
            implementationClass = "app.snapsync.buildlogic.LayerPlugin"
        }
        register("quality") {
            id = "snapsync.quality"
            implementationClass = "app.snapsync.buildlogic.QualityPlugin"
        }
        register("deployment") {
            id = "snapsync.deployment"
            implementationClass = "app.snapsync.buildlogic.DeploymentPlugin"
        }
        register("sentryCocoa") {
            id = "snapsync.sentry-cocoa"
            implementationClass = "app.snapsync.buildlogic.SentryCocoaPlugin"
        }
        register("harnessDriver") {
            id = "snapsync.harness-driver"
            implementationClass = "app.snapsync.buildlogic.HarnessDriverPlugin"
        }
        register("journeyFixtures") {
            id = "snapsync.journey-fixtures"
            implementationClass = "app.snapsync.buildlogic.JourneyFixturesPlugin"
        }
        register("liveEdge") {
            id = "snapsync.live-edge"
            implementationClass = "app.snapsync.buildlogic.LiveEdgePlugin"
        }
    }
}
