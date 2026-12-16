# Validation status — v0.0.1

## Completed in the authoring environment
- Independent Python protocol/configuration suite: six tests passed.
- Shared golden vectors and manifest/Info.plist parsing.
- XcodeGen YAML parsed as YAML (not actual XcodeGen project validation).
- macOS shell script syntax checks passed using bash -n.
- Native Android JUnit and Swift XCTest cases written, not executed.

## Not executed
- Android Gradle dependency resolution, Kotlin compilation, APK generation, unit tests.
- XcodeGen generation, Swift package resolution, Swift compilation, iOS signing, XCTest.
- Actual Google Nearby SDK behavior on the Galaxy S21 Ultra or iPhone.
- Network, background, range or audio validation. No performance values were measured.

The authoring environment is Linux and does not provide Xcode, Android SDK, Gradle or a Kotlin compiler. Native build and hardware validation are necessary before calling this a working intercom or a verified cross-platform transport.

## Decision gate
Build the two apps on a Mac with the appropriate SDKs and install on the two physical phones. Run the foreground baseline, then the intentionally offline direct-link test. If the no-manual-hotspot trial fails, document the outcome; try provisioning the optional iOS hotspot capability or investigate the native Wi-Fi Aware compatibility path. Do not proceed to audio or relay until the measured transport is suitable.
