package com.mystx.app.service

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException

private val lensDirectExecutor = Executor { it.run() }

/**
 * ML Kit's native task cannot be cancelled through Task. A cancelled coroutine stops waiting,
 * but the independent input bitmap and native-operation permit remain owned by the task until
 * its completion callback. Releasing either in a coroutine finally block would allow a use
 * after recycle, or overlapping native work after repeated taps.
 */
internal suspend fun <T> awaitLensTask(
    task: Task<T>,
    ownedBitmap: Bitmap,
    onNativeComplete: () -> Unit
): T = suspendCancellableCoroutine { continuation ->
    val released = AtomicBoolean(false)
    task.addOnCompleteListener(lensDirectExecutor) { completed ->
        val outcome = runCatching {
            if (completed.isCanceled) throw java.util.concurrent.CancellationException("OCR task cancelled.")
            if (!completed.isSuccessful) {
                throw completed.exception ?: IllegalStateException("The recognition task failed.")
            }
            completed.result
        }
        if (released.compareAndSet(false, true)) {
            try {
                if (!ownedBitmap.isRecycled) ownedBitmap.recycle()
            } finally {
                onNativeComplete()
            }
        }
        if (continuation.isActive) {
            outcome.fold(
                onSuccess = { continuation.resumeWith(Result.success(it)) },
                onFailure = { continuation.resumeWithException(it) }
            )
        }
    }
}
