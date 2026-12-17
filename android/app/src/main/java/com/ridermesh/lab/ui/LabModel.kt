package com.ridermesh.lab.ui

import android.app.Application
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.ridermesh.lab.diagnostics.Snapshot
import com.ridermesh.lab.audio.VoiceSnapshot
import com.ridermesh.lab.engine.LabEngine
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class Peer(val id: String, val name: String)
data class Verification(val id: String, val name: String, val code: String, val generation: Long)

/** Immutable projection: the UI cannot mutate protocol, scheduler or transport state. */
data class LabUiState(
    val helmet: Boolean = false, val fieldTag: String = "Indoor", val timing: String = "",
    val internetPath: String = "Not checked", val linkHealth: String = "Not sampled",
    val foregroundActive: Boolean = false,
    val pointToPoint: Boolean = true,
    val rate: Int = 50,
    val powerSummary: String = "Power state not checked",
    val radioSummary: String = "Radio status not checked",
    val radioBlockers: List<String> = emptyList(),
    val role: String = "Idle",
    val state: String = "Ready",
    val peers: List<Peer> = emptyList(),
    val verification: Verification? = null,
    val connectedPeer: Peer? = null,
    val metrics: Snapshot = Snapshot(),
    val running: Boolean = false,
    val duration: Int = 60,
    val incoming: Int = 0,
    val echoSkipped: Int = 0,
    val sendErrors: Int = 0,
    val malformed: Int = 0,
    val runOutcome: String = "Not started",
    val logLines: List<String> = emptyList(),
    val deviceName: String = "Android " + Build.MODEL.take(32),
    val awareStatus: String = "Wi-Fi Aware not checked",
    val voiceBusy: Boolean = false,
    val voice: VoiceSnapshot = VoiceSnapshot()
)

class LabModel(app: Application) : AndroidViewModel(app) {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("RiderMesh-Engine", Process.THREAD_PRIORITY_DEFAULT).apply { start() }
    private val worker = Handler(thread.looper)
    private val latest = AtomicReference<LabUiState?>(null)
    private val publishPending = AtomicBoolean(false)
    private var view by mutableStateOf(LabUiState())
    private val engine = LabEngine(app, worker, ::offer)

    // At most one pending UI publication; stale snapshots are replaced, not queued.
    // No packet data crosses into Compose.
    private fun offer(snapshot: LabUiState) {
        latest.set(snapshot)
        schedulePublish()
    }
    private fun schedulePublish() {
        if (publishPending.compareAndSet(false, true)) {
            main.post {
                latest.getAndSet(null)?.let { view = it }
                publishPending.set(false)
                if (latest.get() != null) schedulePublish()
            }
        }
    }

    private fun act(operation: LabEngine.() -> Unit) {
        worker.post {
            try { engine.operation() }
            catch (e: Exception) { engine.error("Engine operation failed: " + e.message) }
            engine.publish()
        }
    }

    val foregroundActive get() = view.foregroundActive
    val pointToPoint get() = view.pointToPoint
    val strategyLabel get() = if (pointToPoint) "Point-to-point" else "Cluster"
    val rate get() = view.rate
    val powerSummary get() = view.powerSummary
    val radioSummary get() = view.radioSummary
    val radioBlockers get() = view.radioBlockers
    val role get() = view.role
    val canStart get() = role == "Idle" && !foregroundActive
    val state get() = view.state
    val peers get() = view.peers
    val verification get() = view.verification
    val connectedPeer get() = view.connectedPeer
    val metrics get() = view.metrics
    val running get() = view.running
    val duration get() = view.duration
    val incoming get() = view.incoming
    val echoSkipped get() = view.echoSkipped
    val sendErrors get() = view.sendErrors
    val malformed get() = view.malformed
    val runOutcome get() = view.runOutcome
    val logLines get() = view.logLines
    val deviceName get() = view.deviceName
    val awareStatus get() = view.awareStatus
    val internetPath get() = view.internetPath
    val linkHealth get() = view.linkHealth

    val helmet get() = view.helmet
    val fieldTag get() = view.fieldTag
    val timing get() = view.timing
    fun changeHelmet(value: Boolean): Unit = act { this.changeHelmet(value) }
    fun changeTag(value: String): Unit = act { this.changeTag(value) }

    val voiceBusy get() = view.voiceBusy
    val voice get() = view.voice

    fun startVoice(): Unit = act { this.startVoice() }
    fun stopVoice(): Unit = act { this.stopVoice() }
    fun muteVoice(value: Boolean): Unit = act { this.muteVoice(value) }
    fun voiceError(message: String): Unit = act { this.voiceError(message) }

    fun updateReadiness(summary: String, blockers: List<String>): Unit = act { this.updateReadiness(summary, blockers.toList()) }
    fun note(message: String): Unit = act { this.note(message) }
    fun serviceStarted(wakeHeld: Boolean): Unit = act { this.serviceStarted(wakeHeld) }
    fun serviceStopped(): Unit = act { this.serviceStopped() }
    fun startRole(value: String): Unit = act { this.startRole(value) }
    fun changeStrategy(value: Boolean): Unit = act { this.changeStrategy(value) }
    fun changeRate(value: Int): Unit = act { this.changeRate(value) }
    fun changeDuration(value: Int): Unit = act { this.changeDuration(value) }
    fun setName(value: String): Unit = act { this.setName(value) }
    fun request(peer: Peer): Unit = act { this.request(peer) }
    fun verify(expected: Verification, matches: Boolean): Unit = act { this.verify(expected, matches) }
    fun startProbe(): Unit = act { this.startProbe() }
    fun stopProbe(): Unit = act { this.stopProbe() }
    fun reset(reason: String = "Disconnected manually"): Unit = act { this.reset(reason) }
    fun clearCounters(): Unit = act { this.clearCounters() }
    fun error(message: String): Unit = act { this.error(message) }
    fun saveReport(): Unit = act { this.saveReport() }

    fun requestReport(onReady: (String) -> Unit) {
        worker.post {
            val report = engine.currentReport()
            main.post { onReady(report) }
        }
    }

    override fun onCleared() {
        worker.post { engine.dispose(); thread.quitSafely() }
        super.onCleared()
    }
}
