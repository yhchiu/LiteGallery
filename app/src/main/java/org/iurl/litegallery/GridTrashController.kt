package org.iurl.litegallery

import android.app.Activity
import android.os.Bundle
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.iurl.litegallery.MediaTrashExecutor.Outcome

/** The screen owns the queue. Android owns at most one outstanding consent request. */
internal class GridTrashController(
    private val owner: AppCompatActivity,
    private val reload: (changed: Boolean) -> Unit
) : DefaultLifecycleObserver {
    private companion object {
        const val KEY = "grid.system.trash"
    }

    private val executor by lazy { MediaTrashExecutor(owner.applicationContext) }
    // A recreated activity can transiently resume *behind* the permission window.
    // Resume settlement only for a result the old instance already received.
    private var resumeSettlement = false
    private var pending = owner.savedStateRegistry.consumeRestoredStateForKey(KEY)
        ?.getBundle(KEY)?.let { state ->
            resumeSettlement = state.getBoolean("received")
            TrashBatch.restore(state)
        }
    private var settling = false
    private var session: MediaTrashExecutor.Session? = null
    private var reply: CompletableDeferred<Outcome>? = null
    private var result: Outcome? = null
    private var stoppedEarly = false
    private var running = false
    val busy get() = running || pending != null || result != null

    private val launcher = owner.activityResultRegistry.register(
        KEY, owner, ActivityResultContracts.StartIntentSenderForResult()
    ) { settle(it.resultCode == Activity.RESULT_OK) }

    init {
        owner.savedStateRegistry.registerSavedStateProvider(KEY) {
            pending?.let { batch ->
                val saved = batch.save().apply { putBoolean("received", settling || resumeSettlement) }
                Bundle().apply { putBundle(KEY, saved) }
            } ?: Bundle.EMPTY
        }
        owner.lifecycle.addObserver(this)
    }

    suspend fun inspect(state: MediaSelection, progress: suspend (Int) -> Unit) =
        withContext(Dispatchers.IO) { executor.inspect(state, progress) }

    suspend fun execute(
        state: MediaSelection, source: MediaTrashExecutor.Session, progress: (Int) -> Unit
    ) {
        check(!busy)
        stoppedEarly = false
        running = true
        session = source
        result = Outcome(0, 0, 0, state.count)
        try {
            withContext(Dispatchers.IO) {
                state.forEachBatch(MediaTrashExecutor.LIMIT) { rows ->
                    withContext(Dispatchers.Main.immediate) {
                        owner.lifecycle.withResumed { progress(checkNotNull(result).moved) }
                        val answer = submit(state, source, rows)
                        if (answer.remaining > 0 && answer.nextGeneration == null) {
                            throw StopQueue()
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: StopQueue) {
            // The counts already describe a denied, partial or ambiguous batch.
        } catch (_: Exception) {
            stoppedEarly = true
        } finally {
            running = false
            session = null
            reply = null
            showResult()
        }
    }

    private class StopQueue : Exception()

    private suspend fun submit(
        state: MediaSelection, source: MediaTrashExecutor.Session, rows: List<MediaItemSkeleton>
    ): Outcome {
        val job = currentCoroutineContext()
        val wait = CompletableDeferred<Outcome>()
        check(pending == null)
        val previous = checkNotNull(result).moved
        // Cancellation between a committed journal and launch must release every marked row.
        withContext(NonCancellable) {
            val request = withContext(Dispatchers.IO) { executor.prepare(source, state, rows, previous) }
            try {
                job.ensureActive()
                check(resumed() && LocalMediaAccess.scope(owner) == state.scope.access)
                pending = request.batch
                reply = wait
                launcher.launch(IntentSenderRequest.Builder(request.sender).build())
            } catch (e: Exception) {
                pending = null
                reply = null
                withContext(Dispatchers.IO) { executor.abandon(request.batch) }
                throw e
            }
        }
        return wait.await()
    }

    private fun settle(approved: Boolean) {
        val batch = pending ?: return
        if (settling) return
        settling = true
        resumeSettlement = false
        val source = session
        // Independent of the selection job. A stopped or recreated screen must still settle
        // this request, but it has no authority to launch the rest of the original selection.
        owner.lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val outcome = withContext(NonCancellable + Dispatchers.IO) {
                try {
                    executor.settle(batch, approved, source)
                } catch (_: Exception) {
                    Outcome(batch.previous, 0, batch.keys.size, batch.total - batch.previous - batch.keys.size)
                }
            }
            if (outcome.unknown > 0 || approved && outcome.remaining > 0 && outcome.nextGeneration == null) {
                stoppedEarly = true
            }
            settling = false
            pending = null
            result = outcome
            val wait = reply
            reply = null
            if (wait != null) wait.complete(outcome) else showResult()
        }
    }

    private fun resumed() = !owner.isFinishing && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun showResult() {
        val outcome = result ?: return
        if (pending != null || running || !resumed()) return
        result = null
        val text = owner.getString(R.string.batch_trash_result, outcome.moved, outcome.unchanged,
            outcome.unknown, outcome.remaining)
        val message = if (stoppedEarly) owner.getString(R.string.batch_trash_unavailable) + "\n" + text else text
        Snackbar.make(owner.findViewById(android.R.id.content), message, Snackbar.LENGTH_LONG)
            .setTextMaxLines(6).show()
        reload(outcome.moved > 0 || outcome.unknown > 0)
    }

    override fun onResume(owner: LifecycleOwner) {
        if (resumeSettlement) settle(false)
        showResult()
    }
}
