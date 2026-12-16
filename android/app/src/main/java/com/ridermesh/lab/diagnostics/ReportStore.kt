package com.ridermesh.lab.diagnostics

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

/** Private debug reports. No network or external storage permission is used. */
object ReportStore {
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "RiderMesh-ReportWriter").apply { isDaemon = true }
    }

    fun save(context: Context, text: String, archive: String? = null) {
        val directory = File(context.filesDir, "diagnostics")
        writer.execute {
            try {
                check(directory.isDirectory || directory.mkdirs()) { "Could not create diagnostics directory" }
                fun write(file: File) {
                    val atomic = AtomicFile(file)
                    val stream = atomic.startWrite()
                    try {
                        stream.write(text.toByteArray(Charsets.UTF_8))
                        atomic.finishWrite(stream)
                    } catch (e: Exception) {
                        atomic.failWrite(stream)
                        throw e
                    }
                }
                write(File(directory, "latest.txt"))
                if (archive != null) {
                    require(archive.matches(Regex("probe-[0-9]+-[a-f0-9]+[.]txt")))
                    write(File(directory, archive))
                    directory.listFiles { f -> f.name.startsWith("probe-") && f.name.endsWith(".txt") }
                        ?.sortedByDescending { it.lastModified() }?.drop(20)?.forEach { it.delete() }
                }
            } catch (e: Exception) {
                Log.e("RiderMesh", "Could not save diagnostic report", e)
            }
        }
    }
}
