package dev.shashinki.ptp

/**
 * Moves whole PTP containers to and from a device.
 *
 * Calls are **blocking**. [Session] confines them to a single thread, so implementations don't
 * need to be thread-safe with respect to each other, but [EventSource.readEvent] runs on a
 * separate thread at the same time.
 *
 * Implementations throw [PtpTransportException] (or [PtpTimeoutException]) on link failures.
 */
public interface Transport : AutoCloseable {
    /** Sends one container, including a zero-length packet when the USB layer needs it. */
    public fun send(container: Container)

    /** Receives one complete container, reassembling it from as many packets as needed. */
    public fun receive(): Container

    /** Releases the link. Must be safe to call more than once. */
    override fun close()
}

/** Delivers asynchronous PTP events, e.g. from the still-image interrupt endpoint. */
public interface EventSource {
    /** Whether this source can deliver events at all. */
    public val hasEvents: Boolean

    /**
     * Blocks until an event container arrives or [timeoutMs] passes.
     * Returns `null` on timeout. Called from one dedicated thread only.
     */
    public fun readEvent(timeoutMs: Int): Container?
}

/** Monotonic time source in milliseconds. Never wall-clock time. */
public fun interface MonotonicClock {
    public fun nowMs(): Long

    public companion object {
        /** JVM monotonic clock. Android passes `SystemClock::elapsedRealtime` instead. */
        public val System: MonotonicClock = MonotonicClock { java.lang.System.nanoTime() / 1_000_000 }
    }
}
