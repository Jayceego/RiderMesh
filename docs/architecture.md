# Architecture decision record — v0.0.1

Date: 2026-12-16
Status: Source implementation; physical compatibility and native build validation pending.

## Decision
Start with the smallest useful experiment: foreground Nearby Connections cross-platform discovery, manually verified pairing and test traffic. Require a successful local-network baseline and then an offline/no-manual-hotspot trial. The two apps share a service identifier, packet specification and test vectors, not executable code.
A single peer is allowed even though the SDK uses Cluster; additional neighbors are intentionally out of scope. Both peers may initiate synthetic traffic concurrently.

## Components
- Android: MainActivity requests runtime permissions; Jetpack Compose renders LabModel.
- iOS: SwiftUI renders LabModel and records scene phase transitions.
- LabTransport: narrow platform-native interface for advertise/discover/pair/send/close.
- NearbyLabTransport: translates platform SDK discovery, verification, link states and byte payloads into that interface. Bounded SDK in-flight sends. No automatic trust.
- ProbePacket: identical 80-byte format on both platforms.
- ProbeRun: deterministic monotonic timing, timeout and RTT accounting.
- Diagnostic report: text export on the device (no upload is triggered by the app).

## What this experiment cannot establish
- Nearby may choose Bluetooth, Wi-Fi LAN or an internally managed hotspot, depending on actual support. It is not evidence of native Wi-Fi Aware interoperability or multi-hop relaying.
- Apple signing entitlements and location authorization may be necessary for high-speed hotspot medium upgrades. Basic build leaves these entitlements disabled to simplify signing.
- Nearby's app-facing API does not guarantee a datagram deadline or expose the actual medium in this lab. Reliable transfer may queue old frames. Probe timeout is a deadline proxy only.
- Google's Nearby SDK may collect usage diagnostics as documented; the app itself configures no cloud service or analytics. Disable device Usage & diagnostics if desired.
- No microphone, voice codec, audio background mode, relay, production encryption or persistent group membership. No auto-reconnection; after disconnection repeat discovery and compare codes.
- Screen-lock and background continuity are experiments only. iOS may suspend timers/networking. Android deliberately has no foreground service until the real voice session milestone. The app logs app/scene transitions, not a guaranteed signal of actual screen lock.
- The iOS dependency uses the upstream `main` branch because a resolved commit was not available in this environment. Once the first build works, commit Package.resolved, record the SDK revision, and pin it in project.yml. Treat future upgrades as explicit changes.
- Validate Android Play services version, OS and iPhone model on actual devices; a simulator does not validate this transport.

## Next milestone after packet tests
Implement the two-device audio engine behind LabTransport: Opus 16 kHz mono 20 ms frames, bounded jitter buffer, deadline handling, native mic/playback and AEC testing. Prefer a UDP LAN baseline for latency comparison if Nearby's byte payload semantics prove unsuitable. Then add Bluetooth routing and legitimate voice background modes, benchmark lock/unlock and thermal/battery behavior. Only after that investigate direct native Wi-Fi Aware and then three-node forwarding.

## Sources used for implementation
- Android Nearby setup: https://developers.google.com/nearby/connections/android/get-started
- Android discover: https://developers.google.com/nearby/connections/android/discover-devices
- Android pairing: https://developers.google.com/nearby/connections/android/manage-connections
- Swift setup: https://developers.google.com/nearby/connections/swift/get-started
- Swift discovery: https://developers.google.com/nearby/connections/swift/discover-devices
- Swift pairing: https://developers.google.com/nearby/connections/swift/manage-connections
- Swift byte payload: https://developers.google.com/nearby/connections/swift/exchange-data
- SDK source: https://github.com/google/nearby
- Play services releases: https://developers.google.com/android/guides/releases
- SDK offline behavior and diagnostics: https://developers.google.com/nearby/connections/overview
