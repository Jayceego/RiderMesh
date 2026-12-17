package com.ridermesh.lab.transport

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.ridermesh.lab.protocol.VoicePacket
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import com.google.android.gms.tasks.Task

class NearbyLabTransport(
    context: Context,
    private val events: LabTransport.Events,
    private val pointToPoint: Boolean,
    engineLooper: Looper
) : LabTransport {
    private val client = Nearby.getConnectionsClient(context)
    // Separate control timers from callback messages, but both share the engine looper.
    private val handler = Handler(engineLooper)
    private val callbacks = Handler(engineLooper)
    private val callbackExecutor = Executor { task -> callbacks.post(task) }
    private val queuedPayloads = AtomicInteger()
    private val callbackDrops = AtomicInteger()
    private fun dispatch(block: () -> Unit) {
        callbacks.post { if (!closed) block() }
    }
    private var closed = false
    private var peer: String? = null
    private var approved = false
    private var linked = false
    private var attemptGeneration = 0L
    private val inFlight = linkedMapOf<Long, Long>()
    private var ageRefusals = 0L
    private var capacityRefusals = 0L
    override fun oldestPendingMs(): Long = inFlight.values.firstOrNull()?.let {
        ((SystemClock.elapsedRealtimeNanos() - it) / 1_000_000L).coerceAtLeast(0L)
    } ?: 0L
    private var peakInFlight = 0
    override fun queueSummary(): String = "SDK in-flight=" + inFlight.size + "; peak=" + peakInFlight + "; oldest pending=" + oldestPendingMs() + "ms; voice age refusals=" + ageRefusals + "; capacity refusals=" + capacityRefusals + "; capacity=80; inbound callback queue=" + queuedPayloads.get() + "; inbound callback drops=" + callbackDrops.get()
    private val strategy get() = if (pointToPoint) Strategy.P2P_POINT_TO_POINT else Strategy.P2P_CLUSTER

    private fun code(error: Throwable): Int? = (error as? ApiException)?.statusCode
    private fun message(error: Throwable): String = error.message ?: error.javaClass.simpleName
    private fun describe(action: String, error: Throwable): String {
        val n = code(error)
        return "$action failed: ${message(error)}\n${StartRecovery.guidance(n)}"
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            val name = info.endpointName
            val digits = info.authenticationDigits
            dispatch {
                if ((peer != null && peer != endpointId) || linked || approved) {
                    runCatching { client.rejectConnection(endpointId) }; return@dispatch
                }
                peer = endpointId
                attemptGeneration++
                handler.removeCallbacksAndMessages(null)
                events.verification(endpointId, name, digits)
            }
        }
        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            val success = result.status.isSuccess
            val status = result.status.statusCode
            dispatch {
                if (peer != endpointId) return@dispatch
                if (success && approved) {
                    linked = true
                    events.connected(endpointId)
                } else {
                    if (success) runCatching { client.disconnectFromEndpoint(endpointId) }
                    peer = null; approved = false; linked = false; inFlight.clear()
                    events.disconnected(endpointId, "Connection result: " + status + " (" +
                        ConnectionsStatusCodes.getStatusCodeString(status) + "). " + StartRecovery.guidance(status))
                }
            }
        }
        override fun onDisconnected(endpointId: String) {
            dispatch {
                if (peer == endpointId) {
                    peer = null; approved = false; linked = false; inFlight.clear()
                    events.disconnected(endpointId, "Nearby link disconnected. Restart discovery and verify again.")
                }
            }
        }
    }
    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val name = info.endpointName
            val serviceId = info.serviceId
            dispatch {
                if (peer == null && serviceId == SERVICE_ID) events.found(endpointId, name)
            }
        }
        override fun onEndpointLost(endpointId: String) { dispatch { events.lost(endpointId) } }
    }
    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            // The SDK owns its callback thread. Capture arrival time and copy only
            // bounded probe/voice bytes; no decode, echo, or UI update on that thread.
            val arrival = SystemClock.elapsedRealtimeNanos()
            if (payload.type != Payload.Type.BYTES) {
                val id = payload.id
                dispatch { if (linked && approved && peer == endpointId) runCatching { client.cancelPayload(id) } }
                return
            }
            if (queuedPayloads.incrementAndGet() > 256) {
                queuedPayloads.decrementAndGet(); callbackDrops.incrementAndGet(); return
            }
            val bytes = payload.asBytes()
            val data = if (bytes != null && bytes.size in 1..VoicePacket.MAX_WIRE) bytes.copyOf() else ByteArray(0)
            val posted = callbacks.post {
                try {
                    if (!closed && linked && approved && peer == endpointId) events.received(endpointId, data, arrival)
                } finally { queuedPayloads.decrementAndGet() }
            }
            if (!posted) queuedPayloads.decrementAndGet()
        }
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            val status = update.status
            val id = update.payloadId
            if (status == PayloadTransferUpdate.Status.IN_PROGRESS) return
            dispatch {
                if (peer == endpointId && inFlight.remove(id) != null && status != PayloadTransferUpdate.Status.SUCCESS) {
                    events.sendFailure("SDK payload transfer failed (" + status + ")")
                }
            }
        }
    }

    override fun advertise(name: String) = start("Advertising", name, 0)
    override fun discover() = start("Discovery", "", 0)

    private fun stopRadios() {
        runCatching { client.stopDiscovery() }
        runCatching { client.stopAdvertising() }
    }

    private fun start(mode: String, name: String, attempt: Int) {
        if (closed || peer != null) return
        val generation = ++attemptGeneration
        val lowPower = StartRecovery.lowPower(attempt)
        val label = if (lowPower) "low-power fallback" else "standard mode"
        events.status("$mode: starting (attempt ${attempt + 1}/3, $label)")
        fun current() = !closed && generation == attemptGeneration

        fun fail(n: Int?, detail: String, timedOut: Boolean = false) {
            if (!current()) return
            attemptGeneration++
            handler.removeCallbacksAndMessages(null)
            val next = if (peer == null) StartRecovery.nextAttempt(attempt, n, timedOut) else null
            if (next == null) {
                events.error("$mode failed: $detail\n${StartRecovery.guidance(n)}")
                return
            }
            stopRadios()
            runCatching { client.stopAllEndpoints() }
            val nextLabel = if (StartRecovery.lowPower(next)) "low-power discovery/advertising" else "standard mode"
            events.status("$mode failed: $detail. Restarting Nearby in $nextLabel.")
            val retryGeneration = attemptGeneration
            handler.postDelayed({ if (!closed && retryGeneration == attemptGeneration) start(mode, name, next) }, 1500)
        }

        try {
            val task: Task<Void> = if (mode == "Advertising") {
                client.startAdvertising(name, SERVICE_ID, lifecycle,
                    AdvertisingOptions.Builder().setStrategy(strategy).setLowPower(lowPower).build())
            } else {
                client.startDiscovery(SERVICE_ID, discovery,
                    DiscoveryOptions.Builder().setStrategy(strategy).setLowPower(lowPower).build())
            }
            task.addOnSuccessListener(callbackExecutor) {
                if (current()) {
                    attemptGeneration++
                    handler.removeCallbacksAndMessages(null)
                    val text = if (mode == "Advertising") "Advertising; waiting for another phone" else "Searching for nearby RiderMesh phones"
                    events.status("$text ($label)")
                }
            }.addOnFailureListener(callbackExecutor) { fail(code(it), message(it)) }
            handler.postDelayed({ if (current()) fail(null, "SDK startup did not respond within 20 seconds", timedOut = true) }, 20_000)
        } catch (e: Exception) { fail(code(e), message(e)) }
    }

    override fun connect(name: String, endpoint: String) {
        if (closed || peer != null) return
        peer = endpoint
        // Stop active scanning before requesting a connection; discovered endpoint remains valid.
        runCatching { client.stopDiscovery() }
        try {
            client.requestConnection(name, endpoint, lifecycle)
                .addOnFailureListener(callbackExecutor) { if (!closed) events.error(describe("Connection request", it)) }
        } catch (e: Exception) { if (!closed) events.error(describe("Connection request", e)) }
    }

    override fun verify(endpoint: String, approved: Boolean) {
        if (closed || peer != endpoint) return
        try {
            if (approved) {
                this.approved = true
                client.acceptConnection(endpoint, payloads)
                    .addOnFailureListener(callbackExecutor) { if (!closed) events.error(describe("Pairing", it)) }
            } else {
                client.rejectConnection(endpoint)
                    .addOnFailureListener(callbackExecutor) { if (!closed) events.error(describe("Rejection", it)) }
            }
        } catch (e: Exception) { if (!closed) events.error(describe("Pairing", e)) }
    }

    override fun stopDiscoveryAndAdvertising() {
        attemptGeneration++
        handler.removeCallbacksAndMessages(null)
        stopRadios()
    }
    override fun disconnect(endpoint: String) { runCatching { client.disconnectFromEndpoint(endpoint) } }

    override fun send(endpoint: String, data: ByteArray): Boolean {
        val isVoice = VoicePacket.hasMagic(data)
        val limit = if (isVoice) 8 else 80
        if (closed || !linked || !approved || peer != endpoint) return false
        // Do not feed more live audio to a stalled reliable SDK queue.
        // Pending bytes may still arrive late; this cannot retract them.
        if (isVoice && oldestPendingMs() >= LinkPolicy.MAX_PENDING_MS) {
            ageRefusals++; return false
        }
        if (inFlight.size >= limit) { capacityRefusals++; return false }
        return try {
            val payload = Payload.fromBytes(data)
            inFlight[payload.id] = SystemClock.elapsedRealtimeNanos()
            peakInFlight = maxOf(peakInFlight, inFlight.size)
            try {
                client.sendPayload(endpoint, payload).addOnFailureListener(callbackExecutor) {
                    if (!closed && inFlight.remove(payload.id) != null) events.sendFailure(describe("Send", it))
                }
                true
            } catch (e: Exception) {
                inFlight.remove(payload.id)
                events.sendFailure(describe("Send", e))
                false
            }
        } catch (e: Exception) { events.sendFailure(describe("Encode payload", e)); false }
    }

    override fun close() {
        if (closed) return
        closed = true; peer = null; linked = false; approved = false; inFlight.clear()
        stopDiscoveryAndAdvertising()
        runCatching { client.stopAllEndpoints() }
    }
    companion object { const val SERVICE_ID = "com.ridermesh.connectivitylab" }
}
