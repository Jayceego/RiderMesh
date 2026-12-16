package com.ridermesh.lab.transport

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import com.google.android.gms.tasks.Task

class NearbyLabTransport(context: Context, private val events: LabTransport.Events, private val pointToPoint: Boolean = false) : LabTransport {
    private val client = Nearby.getConnectionsClient(context)
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private var peer: String? = null
    private var approved = false
    private var linked = false
    private var attemptGeneration = 0L
    private var inFlight = mutableSetOf<Long>()
    private var peakInFlight = 0
    override fun queueSummary(): String = "SDK in-flight=" + inFlight.size + "; peak=" + peakInFlight + "; capacity=80"
    private val strategy get() = if (pointToPoint) Strategy.P2P_POINT_TO_POINT else Strategy.P2P_CLUSTER

    private fun code(error: Throwable): Int? = (error as? ApiException)?.statusCode
    private fun message(error: Throwable): String = error.message ?: error.javaClass.simpleName
    private fun describe(action: String, error: Throwable): String {
        val n = code(error)
        return "$action failed: ${message(error)}\n${StartRecovery.guidance(n)}"
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (closed || (peer != null && peer != endpointId)) {
                runCatching { client.rejectConnection(endpointId) }; return
            }
            peer = endpointId
            attemptGeneration++
            handler.removeCallbacksAndMessages(null)
            events.verification(endpointId, info.endpointName, info.authenticationDigits)
        }
        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (closed || peer != endpointId) return
            if (result.status.isSuccess && approved) {
                linked = true
                events.connected(endpointId)
            } else {
                if (result.status.isSuccess) runCatching { client.disconnectFromEndpoint(endpointId) }
                peer = null; approved = false; linked = false; inFlight.clear()
                val n = result.status.statusCode
                events.disconnected(endpointId, "Connection result: $n (${ConnectionsStatusCodes.getStatusCodeString(n)}). ${StartRecovery.guidance(n)}")
            }
        }
        override fun onDisconnected(endpointId: String) {
            if (!closed && peer == endpointId) {
                peer = null; approved = false; linked = false; inFlight.clear()
                events.disconnected(endpointId, "Nearby link disconnected. Reset both phones and rediscover.")
            }
        }
    }
    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (!closed && peer == null && info.serviceId == SERVICE_ID) events.found(endpointId, info.endpointName)
        }
        override fun onEndpointLost(endpointId: String) { if (!closed) events.lost(endpointId) }
    }
    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (closed || !linked || !approved || peer != endpointId) return
            if (payload.type == Payload.Type.BYTES) payload.asBytes()?.let { events.received(endpointId, it) }
            else runCatching { client.cancelPayload(payload.id) }
        }
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (closed || update.status == PayloadTransferUpdate.Status.IN_PROGRESS) return
            if (inFlight.remove(update.payloadId) && update.status != PayloadTransferUpdate.Status.SUCCESS) {
                events.sendFailure("SDK payload transfer failed (${update.status})")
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
            task.addOnSuccessListener {
                if (current()) {
                    attemptGeneration++
                    handler.removeCallbacksAndMessages(null)
                    val text = if (mode == "Advertising") "Advertising; waiting for another phone" else "Searching for nearby RiderMesh phones"
                    events.status("$text ($label)")
                }
            }.addOnFailureListener { fail(code(it), message(it)) }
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
                .addOnFailureListener { if (!closed) events.error(describe("Connection request", it)) }
        } catch (e: Exception) { if (!closed) events.error(describe("Connection request", e)) }
    }

    override fun verify(endpoint: String, approved: Boolean) {
        if (closed || peer != endpoint) return
        try {
            if (approved) {
                this.approved = true
                client.acceptConnection(endpoint, payloads)
                    .addOnFailureListener { if (!closed) events.error(describe("Pairing", it)) }
            } else {
                client.rejectConnection(endpoint)
                    .addOnFailureListener { if (!closed) events.error(describe("Rejection", it)) }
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
        if (closed || !linked || !approved || peer != endpoint || inFlight.size >= 80) return false
        return try {
            val payload = Payload.fromBytes(data)
            inFlight.add(payload.id)
            peakInFlight = maxOf(peakInFlight, inFlight.size)
            try {
                client.sendPayload(endpoint, payload).addOnFailureListener {
                    if (!closed && inFlight.remove(payload.id)) events.sendFailure(describe("Send", it))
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
