# Connectivity Lab wire format v1

This is a synthetic transport measurement protocol, not the production audio or mesh protocol.
Both platforms use the Nearby service ID `com.ridermesh.connectivitylab` and Cluster strategy.
The app permits exactly one peer at a time. A person on **each** phone must compare and accept the SDK's matching authentication code; no data is delivered to diagnostics until the local approval and SDK connection both succeed.
Nearby provides encrypted link transport; no independent end-to-end group encryption, membership credentials or persistent identity is implemented.

## Byte payload
80 bytes exactly, unsigned fields in network byte order (big endian):

| Offset | Length | Meaning |
|---:|---:|---|
| 0 | 4 | ASCII RML1 (52 4d 4c 31) |
| 4 | 1 | 1 = probe, 2 = echo |
| 5 | 3 | Reserved, all zero |
| 8 | 8 | Random run identifier |
| 16 | 4 | Sequence number starting at 1 |
| 20 | 60 | Synthetic all-zero body |

Only valid packets from the approved, connected endpoint are processed. On receipt of a probe, the peer echoes the same run/sequence with type 2. Echoes are never echoed. No remote timestamp is required: each initiator records its own monotonic send time, so no clock synchronization is needed. RTT includes both links, SDK processing and peer scheduling. The synthetic payload is not Opus or a representation of actual audio.
Android interprets the 64-bit run identifier as a signed Long internally; its wire bits match the Swift UInt64.

## Measurement
- Nominal target interval: 20 ms, no burst catch-up when the platform suspends a timer.
- Test lengths: 10, 60 or 600 seconds plus 2 seconds to collect outstanding echoes.
- One initiator sends 50 probes/s nominally; echo messages return at the same rate. With both initiators active, the offered traffic is approximately 100 messages/s per direction at the 80-byte wire size (64 kbps per direction before SDK/radio overhead).
- At most 64 unanswered local probes and 80 SDK sends in flight per phone; skipped probes and send errors are reported, so lower offered load cannot be mistaken for success.
- A submitted probe with no echo after two seconds is a timeout. Pending probes remain unsettled when the user manually stops early.
- RTT p50 and p95 use nearest-rank percentiles of echoes returned before timeout. `RTT <=100 ms` reports a count (not a one-way playback deadline).
- Echoes for other runs are ignored. Echoes for the active run but no longer pending count as late/duplicate.
- Cumulative inbound probes, echo drops, malformed payloads and SDK failures are separate from the most recent local probe run; clear counters before each experiment.
- Expected complete-run ticks = seconds × 50; report actual ticks separately. A suspended timer may produce fewer ticks without a packet timeout.
- Payloads cannot be forwarded to other peers in this version.
- Random labels are not credentials, and the service ID is public discovery metadata. Do not approve a stranger.
