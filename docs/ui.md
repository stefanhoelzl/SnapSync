# UI design-system rules

How screens are written and how words are translated. Seeing the screens without a device is the `ui-harness` skill.

Screens (`:ui:screens`) are written only against the `App*` components in `:ui:components`. All
Material 3 styling lives in the components module (the "skin"), so a future skin (for example,
Cupertino) or a swap of the QR library changes one module.

- **Material 3 containment**: only `:ui:components` depends on Material 3, the icon artifact and the QR
  library. The compiler enforces this (`implementation` edges). `:app:desktop`'s control panels are test
  equipment and use raw Material 3, never `App*`.
- **Semantic-only signatures**: an `App*` parameter carries data and meaning (text, fractions, sealed
  semantic values, callbacks, `@Composable` slots). It never carries appearance: no color, text style,
  shape, elevation, `Modifier`, or Material 3 type. **review** (ungated).
- **Components decide nothing**: an `App*` component shows what it is told. Which state is shown, and what a tap
  means, are presentation's (`StatusContainerHost`). **review** (ungated).
- **Design-time variants are distinct components** (`PrimaryButton` vs `SecondaryButton`,
  `AppConfirmDialog` vs `AppDestructiveConfirmDialog`), never a role or flag parameter. **Runtime-data
  variants are sealed values** (`StatusIndicator`). **review**
- **Containers own convention-bearing arrangement.** Insets, title placement, centering, the bottom
  action cluster (`ScreenLayout`), hero layout (`StatusHero`) and QR plus caption (`AppQrCode`) come
  from containers. Raw layout primitives are only for meaning-free geometry. **review**
- **Accessibility and consequence lines**: every interactive row has an explicit role and state and is
  one tap target, a dimmed control stays in the semantics tree, reduce-motion is honoured, and a
  consequence line is derived from the state passed in, never hard-coded. Held by `:ui:screens` UI tests
  and review.
- **Palette**: the skin meets measured AA contrast in both themes over a frozen palette, with no new
  colour token per component. Skin-local, no signature change.
- The inventory grows only when a screen needs it. KDoc on each component is its reference.
  `./gradlew :app:desktop:run` reaches every state through the world inspector's levers.

## Localization

The app ships in English (the base) and German, and is built so that another language is a translated file rather than a
code change. Which languages SnapSync speaks, and what follows them, is capability `localization`.

- **Every word a person reads is a string resource.** `:ui:screens` and `:ui:components` each carry
  `src/commonMain/composeResources/values/strings.xml` (Compose Multiplatform Resources), read with
  `stringResource` / `pluralStringResource`. `values/` is the base language; a translation is
  `values-<lang>/strings.xml` with the same names. A screen's words live in `:ui:screens`, the design
  system's own (the status line, the calendar) in `:ui:components`. Gate: the `HardCodedUiText` detekt
  rule (build-logic's `:detekt-rules`, scoped in `config/detekt/_base.yml`) fails on a letter-bearing string
  literal in either module's main code, in the screen's vocabulary (`:ui:state`) and in the reduction into it
  (`:core:presentation`). What a `Log` is given is no such string; another one nobody reads (a bug report's screen
  label) says so with `@Suppress("HardCodedUiText")`.
- **Only `ui/` turns state into words.** The domain carries facts: `UiState` holds a typed `ScreenMessage`, never a
  sentence, and `CutoffFormatter.coarseDuration` answers a `CoarseDuration`, not "2 weeks". So `:core:*` has no
  resources dependency, and a message nobody worded is a missing `when` branch at compile time (`Words.kt` in
  `:ui:screens`).
- **Dates are the platform's.** `UiState` carries dates as values (`LocalDateTime`, `LocalDate`), never as text.
  `DateFormats` (`ports`) formats a CLDR skeleton (`yMMMd`, `jm`); the `DateFormatting` port answers one through
  `java.time` on the JVM, ICU on Android and `NSDateFormatter` on iOS. `:ui:components` holds no platform code: the
  root hands the screen a `ScreenDates` over the port, and `StatusScreen` provides the formatter for the resolved
  language as `LocalDateFormats`. Month names, day/month
  order and the 12/24-hour clock follow the user. It formats in the language the strings resolved to
  (`date_language` in each translation) and in the device's region, so an English app on a German phone
  reads `5 Oct`, 24-hour time, and never German month names next to English words. `StatusScreen` provides
  it; nothing in the design system spells out a month. Write a skeleton's letters in the order
  `y M E d j m`, which the JVM requires.
- **Text the OS shows is generated from the same file.** Keys prefixed `ios_` / `android_` in
  `:ui:screens`' `strings.xml` are not shown by a screen. The `snapsync.native-strings` plugin writes them
  into iOS's `InfoPlist.xcstrings` (plus the base value in `Info.plist`) and the Android adapter's
  `res/values/strings.xml`. Gate: `HardCodedSystemText` fails on a literal passed to a notification's
  text.
- **The language list is declared once**: `nativeStrings { locales }` in `ui/screens/build.gradle.kts`,
  base first. The plugin turns it into iOS's `CFBundleLocalizations` and Android's
  `locales_config.xml`, so the OS offers exactly those languages, including in its per-app language
  setting. There is no language picker in the app. The generated files are committed and written by
  `build` (`nativeStrings`; `docs/build.md`, "Generated files are written by the build"); the same task fails while
  either UI module's `values-*` directories disagree with the list.
- **The store pages speak the same languages.** `nativeStrings { storeLocales }` names each app language's store
  locale (`en` → `en-US`, `de` → `de-DE`; a tag has no portable store locale to derive). The task also fails while
  `metadata/listing/` or `metadata/screenshots/` holds a `<store-locale>.json` too many or too few, or while a
  translation's keys differ from `en-US.json`'s (`StoreListings`, `_comment` exempt). Every delivery step loops over
  those files (`docs/release.md`, "Listing metadata"). As for `strings.xml`, nothing gates whether a translation
  still says what English says: `metadata/messaging.md` has every language change in the same PR.
- **Tests find nodes by resource, not by copy.** Screen tests look a node up by
  `str(Res.string.x)` (`TestStrings.kt`), so a copy edit breaks no test. The UI test JVMs pin `en-GB`,
  so a date assertion holds on any machine.

**Adding a language:** add `values-<lang>/strings.xml` to both UI modules (including `date_language`),
add the tag to `nativeStrings { locales }` and its store locale to `storeLocales`, add
`metadata/listing/<store-locale>.json` and `metadata/screenshots/<store-locale>.json` (following
`metadata/messaging.md`), render the graphic (`uv run metadata/graphic/render.py`), and run `./gradlew nativeStrings`.
The app screens inside the store screenshots, What's New, the site and the invite page stay English
(capability `localization`).
