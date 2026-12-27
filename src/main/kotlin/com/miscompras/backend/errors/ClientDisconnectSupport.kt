package com.miscompras.backend.errors

import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.ClosedWriteChannelException
import java.io.IOException

internal fun Throwable.isClientDisconnect(): Boolean =
    generateSequence(this) { it.cause }
        .take(16)
        .any { cause ->
            cause is ClosedWriteChannelException ||
                cause is ChannelWriteException ||
                (cause is IOException && cause.message.isDisconnectMessage())
        }

private fun String?.isDisconnectMessage(): Boolean {
    val msg = this?.lowercase() ?: return false
    return msg.contains("broken pipe") ||
        msg.contains("connection reset") ||
        msg.contains("cancelled") ||
        msg.contains("canceled") ||
        msg.contains("closed")
}
