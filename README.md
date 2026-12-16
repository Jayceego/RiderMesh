# RiderMesh Connectivity Lab v0.0.1

Native Kotlin/Jetpack Compose and Swift/SwiftUI source for the first RiderMesh compatibility experiment. This is an **instrumented two-phone packet test**, not an intercom yet. It requires no RiderMesh cloud server, account or API key. It uses Nearby Connections for peer discovery and encrypted links, and requires manual comparison of the same authentication code on both devices.

## Start here: Windows / cloud build

Use [github-cloud-build.md](docs/github-cloud-build.md) to build the Android test APK online using GitHub Actions. No local Android Studio installation is necessary. The workflow runs native unit tests and packages the debug APK. Local Android instructions remain below; iOS development is deferred until a Mac or appropriate remote macOS environment is available.

## Optional local development
This archive contains source, build configuration, bootstrap scripts and native test code. No APK, signed IPA or compiled native build is included: Android SDK/Gradle and Xcode were not available when this archive was authored. Once you install dependencies with internet, testing can take place offline. Use physical devices, not emulators, for wireless validation.

### Android – Samsung Galaxy S21 Ultra
1. Install [Android Studio](https://developer.android.com/studio), Android SDK Platform 35 and Platform Tools via its SDK Manager. Select a JDK 17 or compatible Android Studio JBR for Gradle. Enable Developer Options and USB Debugging on the phone; connect it and accept the debugging prompt.
2. Extract the archive. In Terminal, navigate to the extracted RiderMesh folder, then:
   ```bash
   cd android
   bash scripts/bootstrap-gradle.sh
   ```
   The script downloads official Gradle 8.9, checks its published SHA-256 and generates its wrapper in a temporary minimal project. If Java is not on Terminal's PATH, set JAVA_HOME to the installed JDK/JBR according to your installation (on Mac, Android Studio's JBR is often under /Applications/Android Studio.app/Contents/jbr/Contents/Home). The project uses AGP 8.7.3, Kotlin 2.0.21, Nearby 19.5.0, Android min SDK 28 / target 35.
3. Open the **android** directory (not the repository root) in Android Studio. Wait for Gradle sync and accept requested SDK installation. Select the connected Samsung device, then Run.
4. Optional terminal checks from android:
   ```bash
   ./gradlew :app:testDebugUnitTest :app:assembleDebug
   adb devices
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

On Windows, install Android Studio, ensure Java is on PATH or JAVA_HOME is set, open PowerShell in android, and run:
```powershell
powershell -ExecutionPolicy Bypass -File scripts/bootstrap-gradle.ps1
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```
The execution policy override applies only to the script process; inspect the script first. On Android, the first Advertise/Discover action requests the necessary runtime Nearby permissions. Use a device with Google Play services installed and updated.

### iPhone
1. Install a current [Xcode](https://developer.apple.com/xcode/) compatible with your Mac's macOS and test iPhone's OS. Open it once, complete the first-run setup and sign in to your Apple account. Enable Developer Mode on the iPhone when prompted.
2. Install [Homebrew](https://brew.sh/) if you haven't already. In Terminal:
   ```bash
   brew install xcodegen protobuf
   cd /path/to/RiderMesh/ios
   bash scripts/generate-project.sh
   ```
   XcodeGen turns project.yml into an Xcode project and opens it. Wait for the Google Nearby Swift package to resolve. First native build may be substantial because the SDK contains native code. iOS deployment target is 16.0 (for SwiftUI ShareLink).
3. In Xcode click RiderMesh target → Signing & Capabilities, choose your team and use an available unique Bundle Identifier if needed. Do not change the Nearby service ID: the Android and iOS apps must use the same value. Connect the iPhone, choose that device in the Run destination and press Run. You may need to trust the developer certificate on the phone.
4. Start Advertise/Discover and allow Bluetooth and Local Network access when prompted. Optional high-speed hotspot upgrade requires the proper capabilities, provisioning and runtime location authorization (see below).

The package is resolved from the official google/nearby main branch. When it resolves successfully, save Package.resolved and the exact revision for reproducible builds; this source package does not have a locally verified dependency lock. Run native unit tests via Product → Test when the build succeeds.

#### Optional iOS Wi-Fi hotspot capabilities
Initial project does NOT activate Hotspot Configuration or Access Wi-Fi Information entitlements to simplify personal-team signing. If basic direct discovery fails or bandwidth is insufficient, use a team/profile that can enable them: in Signing & Capabilities add Access Wi-Fi Information and Hotspot Configuration, ensure the developer portal App ID/provisioning profile permits those capabilities, and rebuild. An example entitlement plist is included in RiderMesh/Hotspot.entitlements; use Xcode-generated entitlements or assign that file via Code Signing Entitlements, not both.
In the app while idle, tap the optional location authorization button and grant When In Use if you are testing hotspot bandwidth upgrades. Nearby's automatically negotiated hotspot is not native Wi-Fi Aware; record it as a condition. No Wi-Fi Aware entitlement is enabled in this build.

## First test (5 minutes)
- Keep both phones stationary 1–2m apart. Start with the known offline local hotspot baseline (mobile data off).
- Tap **Advertise** on one, **Discover** on the other, choose the first phone's label.
- Compare the exact displayed code on both. Both riders tap **Codes match** only if it is identical and the other device is recognized.
- Tap **Start probe** on one phone for 10 seconds; the other echoes automatically. Then try both at once, 60 seconds and 10 minutes.
- Share both reports. These are actual runtime values, not simulated results.
- Reset both, switch off the manually configured hotspot, disconnect both devices from existing networks and mobile data, keep Wi-Fi and Bluetooth enabled, then repeat. Do not claim native mesh from a Nearby result.
- See [physical-test-plan.md](docs/physical-test-plan.md) for the full matrix. Record results in docs/results-template.csv.

## What the app includes
- Native Android and iOS screens with the same controls and service ID.
- Nearby Connections Cluster discovery / advertiser / joiner with explicit per-link code approval.
- Two-device only, no silent auto-accept or forwarding.
- 20ms target 60-byte synthetic traffic and bidirectional echo checks.
- RTT p50, p95, timeout, skipped and pending probes, duplicate/late, scheduler gap and SDK failures.
- Report sharing, event log, Android Wi-Fi Aware feature/availability indicator and lifecycle observations.
- Transport interface, packet specification, reference test vectors and native unit test cases.

## Known limitations
No voice, Opus, Bluetooth headset audio, cross-platform Wi-Fi Aware transport, background guarantee, multi-hop, QR joining or production group security. Screen lock is a diagnostic observation, not a capability claim. No automated reconnection. Nearby uses reliable SDK payloads; it may upgrade its wireless medium automatically. SDK diagnostics are governed by the platform's usage preferences. The app itself does not implement cloud services or analytics.
Read [architecture.md](docs/architecture.md) and [protocol-spec.md](shared/protocol-spec.md) for precise design decisions. If the source does not compile on your actual toolchain, share the complete first build error, Xcode/Android Studio version and device OS. Fix compile errors before attempting field tests.

## Validation
Run this independent reference protocol and configuration check on any computer with Python 3:
```bash
python3 tests/check_project.py
```
It validates wire-format examples, permission manifests and the common service ID, not the native code or wireless connection. Kotlin JUnit tests and Swift XCTest tests are supplied for execution in the corresponding toolchains.

## Project layout
```text
android/          Native Kotlin sources, Gradle project, wrapper bootstrap
ios/              Native Swift sources, XcodeGen project, optional hotspot entitlements
shared/           Wire specification and interoperability vectors
docs/             Architecture, device test plan and results template
tests/            Independent reference/configuration checks
```

Next: prove the transport experimentally, then implement real two-way voice using Opus and compare with a local UDP baseline. Do not begin group relay development before HFP audio and cross-platform link constraints are understood.
