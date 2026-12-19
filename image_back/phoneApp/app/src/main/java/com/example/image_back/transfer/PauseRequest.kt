package com.example.image_back.transfer

import java.util.concurrent.atomic.AtomicReference

/**
 * Identifies which local operation should stop after its in-flight chunk.
 *
 * The comparison is deliberately value-based: operation ids cross Activity,
 * Room and notification boundaries as distinct String instances. Using
 * AtomicReference.compareAndSet here would compare object identity and could
 * leave a consumed stop request armed for the next Continue.
 */
internal class PauseRequest {
    private val requestedFor = AtomicReference<String?>(null)

    fun request(localId: String) {
        requestedFor.set(localId)
    }

    fun isRequested(localId: String): Boolean = requestedFor.get() == localId

    fun clear(localId: String) {
        if (requestedFor.get() == localId) requestedFor.set(null)
    }

    fun reset() {
        requestedFor.set(null)
    }

    fun snapshot(): String? = requestedFor.get()
}
