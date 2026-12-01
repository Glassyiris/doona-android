package dev.doona.android.feature

import kotlinx.coroutines.CancellationException

/** [action]'s value, or the exception it failed with; a cancellation is no failure and goes on up. */
internal suspend fun <T> attempt(action: suspend () -> T): Result<T> = try {
    Result.success(action())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Result.failure(error)
}
