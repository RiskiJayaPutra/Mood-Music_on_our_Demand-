package com.mood.app.data.remote

import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response

/**
 * Suspends until this OkHttp [Call] completes, cancelling the underlying call immediately on
 * coroutine cancellation and closing any [Response] delivered concurrently with cancellation.
 */
internal suspend fun Call.awaitCancellableResponse(): Response =
    suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            runCatching { cancel() }
        }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response) { _, value, _ ->
                            runCatching { value.close() }
                        }
                    } else {
                        runCatching { response.close() }
                    }
                }
            },
        )
    }

/**
 * Runs [block] and catches non-cancellation failures into [Result.failure], always rethrowing
 * [CancellationException] to preserve structured coroutine cancellation.
 */
internal inline fun <T> runNonCancellingCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }
