package com.ridermesh.lab.transport

interface LabTransport {
    fun advertise(name: String)
    fun discover()
    fun connect(name: String, endpoint: String)
    fun verify(endpoint: String, approved: Boolean)
    fun stopDiscoveryAndAdvertising()
    fun disconnect(endpoint: String)
    /** Returns false if the bounded SDK send queue is full or closed. */
    fun send(endpoint: String, data: ByteArray): Boolean
    fun queueSummary(): String = "Queue unavailable"
    fun close()

    interface Events {
        fun status(message: String)
        fun error(message: String)
        fun found(endpoint: String, name: String)
        fun lost(endpoint: String)
        fun verification(endpoint: String, name: String, code: String)
        fun connected(endpoint: String)
        fun disconnected(endpoint: String, reason: String)
        fun received(endpoint: String, data: ByteArray)
        fun sendFailure(message: String)
    }
}
