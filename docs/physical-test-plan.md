# Physical-device acceptance checklist

Do these stationary, not while riding. Keep both phones close initially. The first experiment uses actual handsets; only software installation requires internet.

## Preparation
- [ ] Record both phone models, OS versions, Google Play services version and iOS SDK revision.
- [ ] Install and launch the apps. Set distinctive device labels (S21, iPhone).
- [ ] Grant Bluetooth/Nearby devices and local-network prompts. On older Android releases grant location and enable the setting if discovery needs it.
- [ ] Verify that Wi-Fi and Bluetooth radios are enabled on both.
- [ ] Record whether iOS hotspot entitlements/authorization are enabled.
- [ ] Do not share the authentication digits outside the pairing interaction.

## A — Controlled local network baseline
Use a known local Wi-Fi network without internet (e.g. hotspot with mobile data disabled). Keep phones 1–2 metres apart.
1. On A, tap Advertise; on B, tap Discover.
2. Tap the found label. Compare codes on both phones. First test rejection on one device: no connection should be established.
3. Reset both, repeat, confirm matching codes on both. Record discovery and connection time.
4. Clear metrics on both. Choose 10s and tap Start probe on A only. B automatically echoes.
5. Share the diagnostic reports from both phones; record the connection conditions.
6. Repeat with direction reversed, then each phone starting a 60s probe together.
7. Repeat using a 10-minute run. A fully completed 600s run has a target of 30,000 scheduler ticks plus a two-second drain. Lower ticks indicates the test didn't offer the full target load.

## B — No external Wi-Fi network / no manually started hotspot
1. Disconnect both phones from all existing networks; prevent auto-join. Turn mobile data and Personal Hotspot off. Airplane mode plus manually enabled Wi-Fi and Bluetooth may also work, but verify radio settings.
2. Repeat A. Discovery can take longer. Denied permissions, missing SDK transport support or failed bandwidth upgrade may block connection.
3. If discovery fails, swap advertiser/discoverer roles. Check local-network and Bluetooth permissions, SDK logs, and optional iOS hotspot entitlements/location access. Record each attempt rather than claiming a pass.
4. If it works, report "Nearby offline connection without manual hotspot", not verified native Wi-Fi Aware. The SDK may establish an internal hotspot.
5. Do not enable other networks to make a run pass without marking the change.

## C — Disconnection and manual recovery
1. Start a 60s probe, move a phone out of reach or disable its radio; record time and last successful echo.
2. Verify link state or timeouts show disruption. Restore radio and manually re-advertise/re-discover, compare codes again. No auto-reconnection in v0.0.1.

## D — Screen-lock experiment
1. Establish a foreground baseline before locking.
2. Start 600s on both. After 30 seconds, lock one phone for 2 minutes; keep the other visible and observe counters.
3. Unlock, wait for completion, export both reports. Repeat with each device locked and then both.
4. Compare actual ticks with expected ticks, echoed/submitted, gaps, errors and side-by-side timestamps. A large gap or reduced offered load is a failure of continuous scheduling; a good p95 measured only while awake is not a pass.
5. This build has no audio/background capability; a failure is useful evidence, not something to bypass with a fake silent audio stream. The later real voice-session milestone must test 30-minute locked operation.

## E — Stationary range
After close-range B passes, measure 10, 25, 50, 75 and 100 metres in a safe unobstructed location; 60 seconds per point, repeat three times, then an obstructed area. Record measured distance, conditions, and actual throughput. Never extrapolate to 1–3 km.

## Proposed close-range pass criteria
- Manual-code rejection leaves no authorized data path.
- Discovery within 15s and link within 10s after approvals (record stopwatch timings).
- Completed 10 min bidirectional test.
- Actual scheduled ticks >= 90% of target with each phone active.
- At least 99% of submitted probes echoed before 2s timeout; also report RTT <=100ms / submitted, skipped, and send errors.
- p95 RTT <100ms, no unplanned disconnects or large stalls.
These are proposed first gates, not measured facts. They do not certify voice latency, mesh behavior, headset performance or riding reliability.

## Record
For each run: date/time, labels and versions, direction, location/conditions, distance, radio settings, manual hotspot state, entitlements, lock state and timing, discovery/connect times, duration, expected/actual ticks, submitted, echoed, expired, skipped, pending, p50/p95, max gap, errors, outcome, notes and both shared reports.
