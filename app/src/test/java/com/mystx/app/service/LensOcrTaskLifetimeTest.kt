package com.mystx.app.service

import android.app.Application
import android.graphics.Bitmap
import com.google.android.gms.tasks.TaskCompletionSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class LensOcrTaskLifetimeTest {
    @Test
    fun cancellingTheWaitDoesNotRecyclePixelsStillUsedByNativeCode() = runBlocking {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val completion = TaskCompletionSource<String>()
        var releases = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            awaitLensTask(completion.task, bitmap) { releases++ }
        }
        job.cancelAndJoin()
        assertFalse(bitmap.isRecycled)
        assertEquals(0, releases)

        completion.setResult("recognized")
        assertTrue(bitmap.isRecycled)
        assertEquals(1, releases)
    }

    @Test
    fun nativeFailureReleasesPixelsAndSurfacesTheError() = runBlocking {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val completion = TaskCompletionSource<String>()
        var releases = 0
        var error: Throwable? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitLensTask(completion.task, bitmap) { releases++ }
            } catch (failure: IllegalStateException) {
                error = failure
            }
        }
        completion.setException(IllegalStateException("native failure"))
        job.join()
        assertTrue(bitmap.isRecycled)
        assertEquals(1, releases)
        assertEquals("native failure", error?.message)
    }
}
