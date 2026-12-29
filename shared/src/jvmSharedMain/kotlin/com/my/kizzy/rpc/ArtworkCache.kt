package com.my.kizzy.rpc

import java.util.Collections

/**
 * Bounded LRU cache of resolved Discord external asset keys (`mp:external/...`)
 * so repeated track lookups never re-hit Discord's CDN while keeping RAM bounded.
 */
internal object ArtworkCache {
    private const val MAX_ENTRIES = 128

    private val cache: MutableMap<String, String> = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(MAX_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
                size > MAX_ENTRIES
        },
    )

    suspend fun getOrFetch(key: String, fetch: suspend () -> String?): String? {
        return cache[key] ?: fetch()?.also { cache[key] = it }
    }
}
