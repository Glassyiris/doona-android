package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Polls honk's operation at [href] until it ends, and returns it, succeeded or failed. */
internal suspend fun NativeApi.finished(href: String): Operation<JsonElement> {
    while (true) {
        val response = call("GET", href, null)
        val operation = nativeJson.decodeFromString(Operation.serializer(JsonElement.serializer()), response.expectOk("GET", href))
        if (operation.status == OperationStatus.Succeeded || operation.status == OperationStatus.Failed) return operation
        delay(response.retryAfterSeconds.coerceAtLeast(1) * 1_000L)
    }
}

/**
 * Waits for the configuration change honk accepted at [href], and returns its operation. A poll lost after honk took the
 * change, or a failure that [landed], is [ErrorCode.Unconfirmed]; any other failure is [ErrorCode.InvalidArgument], the
 * change refused.
 */
internal suspend fun NativeApi.changed(href: String): Operation<JsonElement> {
    val operation = unconfirmed { finished(href) }
    if (operation.status == OperationStatus.Failed) {
        if (!landed(operation.error?.details)) throw EngineException(ErrorCode.InvalidArgument)
        throw EngineException(ErrorCode.Unconfirmed)
    }
    return operation
}

/** [poll] of an operation honk took; a poll that fails is [ErrorCode.Unconfirmed], as the operation goes on without it. */
internal suspend fun <T> unconfirmed(poll: suspend () -> T): T = try {
    poll()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    throw EngineException(ErrorCode.Unconfirmed)
}

/**
 * Whether a failed write may have changed honk: its error's [details] say the change is in effect or that honk cannot
 * tell (`committed` true or null), or that the file was written (`written` true). The caller then reads before it writes
 * again.
 */
internal fun landed(details: JsonObject?): Boolean {
    val committed = details?.get("committed") ?: return false
    return committed.jsonPrimitive.booleanOrNull != false || details["written"]?.jsonPrimitive?.booleanOrNull == true
}
