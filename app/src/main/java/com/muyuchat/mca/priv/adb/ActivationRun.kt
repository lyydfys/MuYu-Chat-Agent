package com.muyuchat.mca.priv.adb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun validPairingInput(port: Int, code: String) =
    port in 1..65535 && code.length == 6 && code.all { it in '0'..'9' }

/** Main-thread owner. A replaced blocking operation must unwind before the next one starts. */
internal class ActivationRun(private val scope: CoroutineScope) {
    private var running: Job? = null
    private val serial = Mutex()

    fun <T> start(discover: () -> T, failure: () -> Unit, work: suspend (T) -> Unit) {
        cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                serial.withLock {
                    currentCoroutineContext().ensureActive()
                    work(discover())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                if (running === coroutineContext[Job]) failure()
            } finally {
                if (running === coroutineContext[Job]) running = null
            }
        }
        running = job
        job.start()
    }

    fun cancel() {
        val previous = running
        running = null
        previous?.cancel()
    }
}
