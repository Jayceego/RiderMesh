# RiderMesh — agreed product direction
Updated 2026-12-17. Android first; iOS deferred, not abandoned.

## Current evidence and priorities
- Samsung Galaxy S21 Ultra SM-G998N (Android 15) and Xiaomi 21051182G
  (Android 13; does not declare Wi-Fi Aware) are the two available devices.
- v0.0.6: two-way local voice and Samsung helmet Bluetooth call route
  operated in tests. Indoor and wall tests were more usable than earlier
  versions, but outdoor-to-indoor through walls caused long interruptions
  and a disconnect at an uncertain distance below about 25 m.
- No confirmed 25 m, 50–100 m or 1–3 km range. No three-phone over-the-air
  relay, 7–10 rider group, hybrid switchover or iOS voice has been verified.
- Phone is the network node; helmet headset is only an audio peripheral.
- Test stationary before moving-rider trials. Voice is not an emergency
  communication service or substitute for situational awareness.

## Hybrid voice (future, agreed requirement)
Usable without internet, with a separate online transport when available.
Same authenticated private group and portable audio packet model on both.
Offer Offline only, Online only, and Automatic. Auto allows offline-first
(default proposal to conserve allowance) or online-first preference. Switch
when the chosen path is persistently unstable, not on a single weak sample.
Provide hysteresis, deduplication across overlap, route diagnostics and a
brief headset notification when switching or reconnecting. Preserve mute,
headset selection, local playback, group identity across handover. Explicit
notification when both routes are unavailable; no silent claims of coverage.

Offline must work while connected to an internet-capable router or hotspot
or with mobile data enabled, where hardware permits concurrent interfaces.
Do not require users to disable internet to use local communication.
Native Wi-Fi Aware is optional, not universal; investigate UDP LAN,
Nearby, and viable P2P APIs behind the transport interface. Nearby may
choose or change radio media; default network validation does not identify
the actual local voice medium. Validate coexistence on actual devices.
Official references:
- https://developers.google.com/android/reference/com/google/android/gms/nearby/connection/ConnectionType
- https://developer.android.com/reference/android/net/NetworkCapabilities

## Hard no-bill limits (future, agreed requirement)
Target group: seven riders, maximum six hours per ride, three rides/month.
Worst case online = 7 × 6 × 3 × 60 = 7,560 participant-minutes/month.
Example if only three hours per ride are online = 3,780 participant-minutes.
Actual usage depends on every connected participant and provider metering.

Candidate online voice: managed WebRTC/SFU (e.g. LiveKit Cloud). Earlier
planning allowance of 5,000 participant-minutes and 50 GB transfer/month
is NOT a contractual guarantee; verify current plan and hard-stop mechanics
before provisioning. Seven riders cannot spend all 18 hours online under
a 5,000-minute allowance. Avoid paid plans, automatic paid upgrades and
uncontrolled overages; if a provider cannot safely enforce no-bill behavior,
do not activate it. Provider quotas can change.

Proposed budget guardrails (configure against the verified actual quota):
- 80%: notify group/admin (4,000 participant-minutes in example).
- 90%: strongly prefer offline when usable (4,500 in example).
- 95%: reject new online reservations and disconnect existing online voice
  before hard limit (4,750 in example). Offline operation remains usable.
- Track transfer and other billable meters, not minutes alone. Apply
  equivalent early thresholds and safety buffers.
Use authoritative atomic shared accounting and expiring server-side
reservations/tokens including all participants, buffered provider telemetry,
worst-case costs for live sessions and in-flight data. Offline mode must
actually leave hosted media rooms to stop participant-minute usage.
If accounting or server unavailable, fail closed for online use. Reset
budgets on provider billing boundaries. Do not count on client counters or
alerts alone to prevent charges. No hosted account created by v0.0.7.

## Ride DJ / shared music (future, agreed requirement)
- A rider uploads audio files they are authorized to distribute to a private
  group library remotely; invited members receive an availability notice,
  can download before rides from different places, and play locally offline.
- Wi-Fi-only download option; explicit download progress, integrity checks
  with content hashes, file size limits, deletion and storage management.
- All riders obtain identical local file versions. DJ sends lightweight
  track ID, position and synchronized start/pause/seek commands; no need to
  relay full music streams during a ride. Local clock correction and modest
  drift compensation. Allow participant opt-out, individual volume/mute,
  DJ handoff and playlist. Pause sync when unreliable, resume safely.
- Prioritize voice, duck music during conversations, never require a rider
  to interact with the phone while moving. Test Bluetooth routing/headroom.
- Spotify offline downloads are protected app-managed files, not ordinary
  music files that RiderMesh may import and redistribute. Only share files
  for which users have the necessary distribution rights.
- Optional encrypted local file transfer before ride as a fallback.
- Candidate hosted backend: Supabase Auth/database/private storage. Earlier
  planning figures: 1 GB storage, 5 GB uncached and 5 GB cached monthly
  egress on Free; free projects may pause. Verify limits and terms before
  adopting. Cloudflare R2 is another possibility (earlier 10 GB-month free
  storage, no direct egress fee, but billable operations/overage possible);
  avoid any payment-enabled service without explicit agreement. Firebase
  storage billing requirements make it less attractive for strict no-bill
  use. Do not create a paid plan automatically.
- Upload/download quota enforcement at server, group membership checks
  on every request, private bucket, short-lived signed URLs, revocation,
  no permanent public links or service keys in client. Soft warning at 80%,
  restricted new transfers near 90%, hard cutoff with headroom by 95%,
  including storage, egress, operations and cache effects. Example: 100 MB
  of new music × six other riders = ~600 MB download traffic. Local files
  continue to work after quotas are reached. Do not rely on alerts alone.

## Security and portable design
Keep transport, audio, authentication, quotas, routing, playlist and UI
separate. Use standard group authentication and encryption, vetted
protocols/implementations, encrypted opaque relay payload, replay
protection, member revocation, secure local keys; no invented crypto.
Bluetooth/nearby endpoint labels are not durable identities. Lab pairing
code only verifies a single connection, not production group membership.
No recordings in diagnostics. Android Kotlin/Java now, future Swift
adapter using the same documented wire protocol and test vectors.

## Incremental releases (targets, not commitments)
| Version | Milestone | Exit criterion |
|---|---|---|
| 0.0.7 | Link congestion control, coexistence diagnostics, relay simulation | Compare stationary indoor/wall/open tests; host relay tests pass |
| 0.0.8 | Online voice prototype, behind transport abstraction | Authenticated two-device online voice; quota guard verified before provider use |
| 0.0.9 | Automatic mode/failover and notifications | Stable offline/online handover, no duplicate audio, fail-closed budget |
| 0.0.10 | Physical three-device multi-hop | A-C cannot connect directly; B relays; authenticated links, no duplicate audio |
| 0.0.11 | Group voice, route recovery | 3–5 then 7 devices, simultaneous speakers, alternate route |
| 0.1 | Android field beta | 7-rider ride-duration, battery, locked screen, helmet and latency validation |
| Later | Ride DJ and remote library; iOS support | Quota-safe private transfers, local playback sync, actual cross-platform verification |

The simulation in 0.0.7 is not physical mesh. Online and music work can
proceed while waiting for a third Android phone, but real multi-hop
validation cannot be skipped. Do not market range until measured.
