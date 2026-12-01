# doona-Android

Native Android client for the honk backend, in doona's standard-edition look, in Jetpack Compose. The design system
has three layers (`designsystem/`): `tokens` holds the raw values taken from doona's design tokens (palette, type, spacing
and radius scales, sizes); `theme` names them as roles (`DoonaTheme.colors.surface`, `.colors.text.secondary`,
`.spacing.section`, `.type.body`); `components` holds the `Doona*` components, each with its defaults next to it. Screens
and components read roles only.

By default, choosing a node applies to both TCP and UDP. Turn on separate selection in a group
to choose a different node for each protocol.

Auto and the region groups use honk's Score policy. Proxy and the rule groups remain Selectors.
Pinning a Score member overrides automatic selection until you clear the pin. A TCP setup failure
can try one other eligible member before the app sends any data; the retry shares the original deadline.
A network outage does not permanently exclude failed nodes or start background probes. A subscription
refresh keeps probe latency for unchanged nodes.

`Engine.renameSubscription` changes only the display name. Names may repeat because subscriptions,
node memberships and selections use IDs. Add and rename accept 1 to 64 Unicode code points after
trimming and reject controls and line separators. `Engine.nodeShareLink` returns a `ShareLink` only
for a `share_links` feed; read its `uri` explicitly when sharing. Other formats, local nodes and
unknown IDs return `NotFound`. Refresh a legacy subscription with no recorded format before sharing.

`Engine.setDnsUpstreams` persists one to four distinct unicast IPv4 or IPv6 endpoints in preference order. The default
is `1.1.1.1:53`, then `8.8.8.8:53`. A bare IP uses port 53; use `IP:port` or `[IPv6]:port` to
override it. `effectiveConfig().dnsUpstreams` reports the active endpoints. New UDP DNS queries and
new TCP DNS connections use the list immediately; existing TCP DNS connections keep theirs.
This setting does not change Android's bootstrap resolvers for node hostnames.

```sh
. ~/.cache/android-dev/env.sh
./gradlew spotlessCheck :app:lintDebug :app:testDebugUnitTest verifyRoborazziDebug
./gradlew recordRoborazziDebug                        # rewrite the goldens in app/src/test/screenshots after a change you meant
./gradlew recordRoborazziDebug -Ddoona.shots=<dir>    # the same renders in <dir>, to look at without touching the goldens
tools/check-tokens.sh                                 # check literal values outside the token files and spacing values against the RV scale
tools/check-components.sh                             # an RV page composes the library: no raw dp, colour, text style, Text/Icon or clickable (tools/check-components.allow lists the existing exceptions)
tools/check-layers.sh                                 # material3 and tokens stay in designsystem/; feature/ and the RV pages build no interactive element
tools/check-samples.sh                                # src/main names no sample, `*Sample` binding or RvData that only src/debug declares
```

To reproduce the pull request APK, run `./gradlew assembleRelease -Pdoona.coreProfile=ci-release`.
This builds the Rust core with thin LTO and 16 codegen units. `./gradlew assembleRelease` uses fat LTO and one codegen unit.
Both commands sign the APK with the local debug key. Before publishing, sign with the release key and compare the
SHA-256 certificate digest from `apksigner verify --print-certs <apk>` with the release certificate's fingerprint.
Both builds check that every native library in the APK has ELF LOAD segments aligned to at least 16 KiB.

Production RV pages have their own screenshot and layout tests. `RvPageEndTest` checks that the last line clears
navigation bars and pinned controls. `RvLanguageShotTest` taps the last language in landscape at font scale 2.0
and checks the page for clipped text. `ScreenshotTest` captures the six component galleries and runs Google's
accessibility checks on each capture; `RvSpacingCheckTest` measures gallery spacing.

`tools/duck.py` and `tools/fonts.py` rebuild the duck mark and the fonts from a doona checkout (fontTools and brotli for
the fonts); `NOTICE` lists their licences. The font holds only the characters the string resources and Kotlin sources use, so
rebuild it when either gains a character: `uv run --offline --no-project --with fonttools --with brotli python -I
tools/fonts.py <doona checkout> app/src/main`. A character the font lacks falls back to a system face, in another weight
and with a taller line, so a rebuild that takes in such a character moves the rows that show it. To add only the
characters a change needs, pass `--add <files>` after `app/src/main`: the files keep what they hold and gain those
characters. A rebuild keeps the bounding box of the files it replaces; `FontMetricsTest` pins the metrics, and
`tools/font_metrics.py <old dir> <new dir>` compares two builds.

## Diagnostic capture

`AppContainer.logLevels` owns the core log level for the process. A new process starts at Info.
Selecting Debug starts a one-hour capture measured in elapsed time, including deep sleep.
`remainingMs()` gives the countdown. The capture ends when the tunnel stops or fails, or
when the app writes a report. If the core refuses the reset, the app retries once. The app
never saves the level.

The app and VPN service share a ring of 200 recent events. One background writer saves each
event's time, level and scrubbed text in the app's no-backup directory. Reports load the saved
events after a restart. Visited domains and app package names stay in memory; a process that dies
before a write finishes can lose the newest events. A JVM crash file preserves up to 50
allowlisted actions from its own process within the 64 KiB file limit.

`AppEventRingTest` uses a fresh event log per test and a plain Android `Application`. App startup
and background workers cannot write into the ring under test.

The ZIP records each group's TCP and UDP choices and pins using scrubbed node and group identifiers.

The ZIP omits node endpoints and local IP addresses by default. With either option enabled, it
reads endpoints only for listed nodes or IPs from Android's active link. For structured event
records, the ZIP and GitHub draft omit visited domains by default and include app package names
by default. Neither output extracts these fields from log text or collects new traffic data.
Subscription links, tokens, credentials and raw payloads are not export options.

A report can also include a GitHub link that fills in the bug form with failure context, device details,
and at most 50 recent actions. The ZIP and link use the same scrubber and event snapshot. The link drops
the oldest actions first to keep the encoded URL below 8,000 characters. No network request is made;
the reporter completes the remaining fields and attaches the ZIP on GitHub.

## Icons and flags

`:icons` holds the complete Material Symbols Rounded set (Apache-2.0): filled, weight 500, 24 px, one vector drawable
`sym_<name>` each, and the weight-600 variants `sym_add_w600` and `sym_close_w600`. `tools/gen_icons.py` regenerates the
module from a pinned commit of google/material-design-icons; `--work` is a new, empty directory outside the
repository. The app names an icon only by a static `dev.doona.android.icons.R.drawable.sym_*`
field, so the release build's resource shrinker keeps the ones the code uses and strips the rest;
`tools/check-layers.sh` fails on `getIdentifier(` anywhere, which would keep them all. `NOTICE` and the modules'
`NOTICE` files list the licences.

`:flags` holds the complete circle-flags set (MIT): every flag of upstream's `flags/*.svg` as a vector drawable
`flag_<code>` (a `-` in the code written `_`), and `flagResource(code)`, the generated `when` from a code (any case, with
upstream's links such as `uk` and `un`) to its drawable, or null. A flag is chosen by code at run time, so a release
build keeps all of them once the table is reachable. `tools/gen_flags.py` regenerates it from a pinned commit of
HatScripts/circle-flags with its own SVG converter, which accepts only the shapes upstream uses; language flags and the
non-geographic ones in `flags/other` are not included. `:flags:testDebugUnitTest` checks that the table reaches every
drawable.

## Components

The design system is `designsystem/rv`. A page composes its parts and rebuilds none of them
(`tools/check-components.sh`, `tools/check-layers.sh`); their layout and spacing follow `docs/LAYOUT-RULES.md`.

## Writing a screen

See `feature/traffic/RvTrafficScreen.kt` for a production RV screen.

- Keep native API calls in the ViewModel. The route collects state with `collectAsStateWithLifecycle()` and passes the model and callbacks to the screen.
- Use components and spacing tokens from `designsystem/rv`. Disable unavailable actions; never pass an empty callback to an enabled control.
- Put UI strings in all three resource directories: `values`, `values-zh-rTW` and `values-zh-rCN`.
- Test the ViewModel with native API fixtures. Keep layout and screenshot tests with the RV page tests.

## Release notices

From this directory, build with `./gradlew assembleRelease`. Run `python3 tools/notices.py` to check
the checked-in inventory and the notices inside the APK. The generator uses Python's standard library,
the project's Gradle wrapper and the pinned Rust toolchain with `rust-docs` installed. After a dependency
or licence change, run `python3 tools/notices.py --write`, rebuild the APK and run the check again.
After a change to `geo-pins.json` alone, `python3 tools/notices.py --geo-pins` rewrites the Geo entries
without an APK; the weekly [Geo workflow](../../.github/workflows/geo-bundle.yml) runs it.
The Maven list covers runtime archives before shrinking, not build plugins, test artifacts or the Compose BOM.
Gradle resolves parent POMs when a library inherits its licences. Each Geo DAT appears in the inventory
only if the APK contains it; bundled bytes must match the pin.

`assets/licenses/index.json` (schema `2`) has two fields besides `schema`:

- `components`: each entry gives `kind`, `name`, `version`, `source` and the SPDX expression in
  `license`. Group entries by the identifiers in `bodies`, but display the expression so readers can
  distinguish `OR`, `AND` and `WITH`. `LicenseRef-` terms have no SPDX body; see `notice` and `extras`.
  Display the component's `attribution` lines and `notice` alongside its licence. Each `extras` entry
  gives the upstream `file`, its `text` key and a `comment` explaining why the full text is retained.
- `ranges`: maps each body identifier or extra text key to `[byteOffset, byteLength]` in
  `licenses/notices.txt`. Read that byte range before decoding UTF-8. Components can share a range,
  including when two archives contain identical NOTICE files.

The `project` component uses the `doona-core` manifest and repository `LICENSE`. The standard bodies in
`tools/spdx/` come from the [SPDX licence list, v3.27.0](https://github.com/spdx/license-list-data/tree/v3.27.0/text).
The generator compares the complete upstream file, ignoring layout, recognised licence titles and
attribution fields. If it cannot match the body, it keeps the original file, including extra terms.
It always retains component NOTICE files, even when their contents match a standard licence.

When adding artwork, classify the release resources in `tools/notices.py`; record each logo's upstream
revision, copyright status and trademark restrictions. Do not list artwork from an unmerged branch.
`tools/notice-sources.json` records upstream paths for licence files missing from published packages and
for the reviewed Geo inputs. Distribution conditions appear in [Third-party notices](../../THIRD_PARTY_NOTICES.md).
