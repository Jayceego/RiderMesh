package com.ridermesh.lab.transport

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*

class NearbyLabTransport(context: Context, private val events: LabTransport.Events) : LabTransport {
    private val client = Nearby.getConnectionsClient(context)
    private var closed = false
    private var peer: String? = null
    private var allowedPeer: String? = null
    private val inFlight = mutableSetOf<Long>()

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (closed || (peer != null && peer != endpointId)) {
                client.rejectConnection(endpointId); return
            }
            peer = endpointId
            events.verification(endpointId, info.endpointName, info.authenticationDigits)
        }
        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (closed || peer != endpointId) return
            if (result.status.isSuccess && allowedPeer == endpointId) events.connected(endpointId)
            else {
                if (result.status.isSuccess) client.disconnectFromEndpoint(endpointId)
                peer = null; allowedPeer = null; inFlight.clear()
                events.disconnected(endpointId, "Connection result: ${result.status.statusCode}")
            }
        }
        override fun onDisconnected(endpointId: String) {
            if (!closed && peer == endpointId) {
                peer = null; allowedPeer = null; inFlight.clear()
                events.disconnected(endpointId, "Nearby link disconnected")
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
            if (closed || allowedPeer != endpointId) return
            if (payload.type == Payload.Type.BYTES) payload.asBytes()?.let { events.received(endpointId, it) }
            else client.cancelPayload(payload.id)
        }
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (closed || update.status == PayloadTransferUpdate.Status.IN_PROGRESS) return
            if (inFlight.remove(update.payloadId) && update.status != PayloadTransferUpdate.Status.SUCCESS) {
                events.sendFailure("SDK payload transfer failed (${update.status})")
            }
        }
    }
    override fun advertise(name: String) {
        client.startAdvertising(name, SERVICE_ID, lifecycle, AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build())
            .addOnSuccessListener { if (!closed) events.status("Advertising; waiting for another phone") }
            .addOnFailureListener { if (!closed) events.error("Advertising failed: ${it.message}") }
    }
    override fun discover() {
        client.startDiscovery(SERVICE_ID, discovery, DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build())
            .addOnSuccessListener { if (!closed) events.status("Searching for nearby RiderMesh phones") }
            .addOnFailureListener { if (!closed) events.error("Discovery failed: ${it.message}") }
    }
    override fun connect(name: String, endpoint: String) {
        if (closed || peer != null) return
        peer = endpoint
        client.requestConnection(name, endpoint, lifecycle)
            .addOnFailureListener { if (!closed) events.error("Connection request failed: ${it.message}") }
    }
    override fun verify(endpoint: String, approved: Boolean) {
        if (closed || peer != endpoint) return
        if (approved) {
            allowedPeer = endpoint
            client.acceptConnection(endpoint, payloads)
                .addOnFailureListener { if (!closed) events.error("Pairing failed: ${it.message}") }
        } else {
            client.rejectConnection(endpoint)
                .addOnFailureListener { if (!closed) events.error("Rejection failed: ${it.message}") }
        }
    }
    override fun stopDiscoveryAndAdvertising() { client.stopDiscovery(); client.stopAdvertising() }
    override fun disconnect(endpoint: String) { client.disconnectFromEndpoint(endpoint) }
    override fun send(endpoint: String, data: ByteArray): Boolean {
        if (closed || allowedPeer != endpoint || inFlight.size >= 80) return false
        val payload = Payload.fromBytes(data)
        inFlight.add(payload.id)
        client.sendPayload(endpoint, payload).addOnFailureListener {
            if (!closed && inFlight.remove(payload.id)) events.sendFailure("Send rejected: ${it.message}")
        }
        return true
    }
    override fun close() {
        closed = true; allowedPeer = null; inFlight.clear()
        client.stopDiscovery(); client.stopAdvertising(); client.stopAllEndpoints()
    }
    companion object { const val SERVICE_ID = "com.ridermesh.connectivitylab" }
}
