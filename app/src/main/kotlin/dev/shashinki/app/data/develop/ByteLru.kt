package dev.shashinki.app.data.develop

/**
 * A small thread-safe LRU of byte arrays, bounded by total bytes and by entry count. Photo data
 * lives only in memory (D44), so this is the whole cache.
 */
class ByteLru(private val maxBytes: Long = Long.MAX_VALUE, private val maxEntries: Int = Int.MAX_VALUE) {
    private val map = LinkedHashMap<String, ByteArray>(16, 0.75f, true)
    private var bytes = 0L

    @Synchronized
    operator fun get(key: String): ByteArray? = map[key]

    @Synchronized
    fun put(key: String, value: ByteArray) {
        map.put(key, value)?.let { bytes -= it.size }
        bytes += value.size
        val it = map.entries.iterator()
        while ((bytes > maxBytes || map.size > maxEntries) && it.hasNext()) {
            val eldest = it.next()
            if (eldest.key == key) continue // never evict what was just added
            bytes -= eldest.value.size
            it.remove()
        }
    }

    /** Drops everything except [keep]. */
    @Synchronized
    fun retainOnly(keep: String?) {
        val kept = keep?.let { map[it] }
        map.clear()
        bytes = 0
        if (keep != null && kept != null) put(keep, kept)
    }

    @Synchronized
    fun clear() = retainOnly(null)

    @get:Synchronized
    val size: Int get() = map.size

    @get:Synchronized
    val totalBytes: Long get() = bytes

    @Synchronized
    operator fun contains(key: String): Boolean = key in map
}
