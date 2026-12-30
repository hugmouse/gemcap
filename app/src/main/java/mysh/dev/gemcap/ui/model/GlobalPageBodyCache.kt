package mysh.dev.gemcap.ui.model

import android.util.Log
import kotlinx.collections.immutable.ImmutableList
import mysh.dev.gemcap.domain.GeminiContent
import java.lang.ref.WeakReference

/**
 * Single process-wide LRU cache for loaded page bodies, shared by every tab.
 *
 * Previously each tab owned an unbounded page cache, so memory grew with the
 * number of tabs times the pages visited in each. Bodies are now keyed by
 * (tabId, url) in one access-ordered map with two simultaneous bounds:
 * [MAX_BYTES] of estimated body size and [MAX_ENTRIES] entries, whichever is
 * hit first. Least-recently-used bodies are evicted first; the active tab's
 * displayed page is pinned and never evicted while active.
 *
 * Only bodies live here. Titles, URLs, history and scroll positions stay in
 * [TabState]'s own metadata stores, so eviction never loses them: a later
 * lookup for an evicted body simply misses ([PageCache] is not returned) and
 * the caller refetches the page. [MAX_BYTES] sits next to the existing
 * 50 MB embedded-media cache: a single response body can be up to 16 MB
 * (GeminiClient), but the estimator counts the raw string AND the parsed
 * line substrings (both are real copies), so max-size bodies estimate at
 * several times their wire size and are typically never retained — the
 * 32 MB budget effectively retains a few typical gemtext pages for instant
 * back/forward. The entry cap is a backstop against estimation error on
 * tiny, link-heavy pages.
 *
 * NOTE (known limitation): the bound applies to RETAINED bodies. A single
 * oversized body is shown live from the tab's own fields and held there
 * until navigation/close, so many tabs open on oversized pages can exceed
 * the bound in aggregate live heap. [MAX_BYTES] is therefore a cache bound,
 * not a whole-app memory bound (which also includes the 50 MB media cache
 * and decoded bitmaps).
 *
 * All operations are guarded by one lock; eviction listeners are invoked
 * after the lock is released so a listener can never deadlock the cache.
 */
class GlobalPageBodyCache(
    private val maxBytes: Long,
    private val maxEntries: Int
) {
    companion object {
        const val MAX_BYTES = 32L * 1024 * 1024
        const val MAX_ENTRIES = 64

        val shared: GlobalPageBodyCache = GlobalPageBodyCache(MAX_BYTES, MAX_ENTRIES)
    }

    private data class Key(val tabId: String, val url: String)

    private class Entry(val page: PageCache, val sizeBytes: Long)

    private val lock = Any()

    // Access-ordered: iteration runs least- to most-recently-used.
    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private val pinnedKeys = mutableSetOf<Key>()
    private val tabs = mutableMapOf<String, WeakReference<TabState>>()
    private var totalBytes = 0L

    fun put(tabId: String, url: String, page: PageCache) {
        val key = Key(tabId, url)
        val sizeBytes = estimatePageBodyBytes(page.content, page.rawBody)
        val evicted = mutableListOf<Key>()
        synchronized(lock) {
            val removed = entries.remove(key)
            if (removed != null) totalBytes -= removed.sizeBytes
            // A single body larger than the whole budget is shown live but
            // never retained; back/forward to it refetches instead.
            if (sizeBytes <= maxBytes) {
                entries[key] = Entry(page, sizeBytes)
                totalBytes += sizeBytes
                pruneLocked(evicted)
            } else if (removed != null) {
                // The stale body was dropped without a retained replacement.
                evicted += key
            }
        }
        notifyEvicted(evicted)
    }

    fun get(tabId: String, url: String): PageCache? = synchronized(lock) {
        entries[Key(tabId, url)]?.page
    }

    fun pin(tabId: String, url: String) {
        synchronized(lock) {
            pinnedKeys.removeAll { it.tabId == tabId }
            pinnedKeys += Key(tabId, url)
        }
    }

    fun unpinTab(tabId: String) {
        synchronized(lock) {
            pinnedKeys.removeAll { it.tabId == tabId }
        }
    }

    fun registerTab(tab: TabState) {
        synchronized(lock) {
            tabs[tab.id] = WeakReference(tab)
        }
    }

    /** Drops every body, pin and registration belonging to a closed tab. */
    fun removeTab(tabId: String) {
        synchronized(lock) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.tabId == tabId) {
                    totalBytes -= entry.value.sizeBytes
                    iterator.remove()
                }
            }
            pinnedKeys.removeAll { it.tabId == tabId }
            tabs.remove(tabId)
        }
    }

    fun currentApproxBytes(): Long = synchronized(lock) { totalBytes }

    fun currentEntryCount(): Int = synchronized(lock) { entries.size }

    private fun pruneLocked(evicted: MutableList<Key>) {
        val iterator = entries.entries.iterator()
        while ((totalBytes > maxBytes || entries.size > maxEntries) && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key in pinnedKeys) continue
            totalBytes -= entry.value.sizeBytes
            evicted += entry.key
            iterator.remove()
        }
        if (totalBytes > maxBytes || entries.size > maxEntries) {
            // Everything left is pinned; exceeding the bound here is visible
            // rather than silent (check pin bookkeeping if this fires).
            Log.w(
                "GlobalPageBodyCache",
                "Over bound with only pinned entries: bytes=$totalBytes/$maxBytes entries=${entries.size}/$maxEntries"
            )
        }
    }

    private fun notifyEvicted(evicted: List<Key>) {
        for (key in evicted) {
            val tab = synchronized(lock) { tabs[key.tabId]?.get() }
            tab?.onPageBodyEvicted(key.url)
        }
    }
}

/**
 * Approximate heap cost of a cached body: string payloads at their worst-case
 * UTF-16 size, byte-array payloads at face value, plus a fixed per-item
 * overhead for the parsed content objects. Deliberately an estimate; the
 * entry cap in [GlobalPageBodyCache] bounds the error from below.
 *
 * MAINTENANCE: every field of every [GeminiContent] subtype must be accounted
 * for here (including sets like Link.flags and mimeType strings). The `when`
 * is exhaustive over subtypes, but new FIELDS on existing subtypes escape
 * accounting silently — that is how Link.flags was missed initially.
 */
internal fun estimatePageBodyBytes(
    content: ImmutableList<GeminiContent>,
    rawBody: String?
): Long {
    var total = 64L + content.size * 8L
    total += (rawBody?.length ?: 0) * 2L
    for (item in content) {
        total += 96L
        total += when (item) {
            is GeminiContent.Text -> item.text.length * 2L
            is GeminiContent.Link ->
                (item.url.length + item.text.length +
                    (item.resolvedUrl?.length ?: 0) + (item.labelIcon?.length ?: 0)) * 2L +
                    item.flags.size * 32L
            is GeminiContent.Heading -> item.text.length * 2L
            is GeminiContent.ListItem -> item.text.length * 2L
            is GeminiContent.Quote -> item.text.length * 2L
            is GeminiContent.Preformatted -> (item.text.length + item.alt.length) * 2L
            is GeminiContent.Image ->
                item.data.bytes.size + (item.url.length + item.mimeType.length) * 2L
            is GeminiContent.EmbeddedMedia ->
                (item.data?.bytes?.size ?: 0) +
                    (item.url.length + item.mimeType.length + item.linkText.length +
                        (item.errorMessage?.length ?: 0) +
                        (item.dataFilePath?.length ?: 0)) * 2L +
                    if (item.downloadProgress != null) 32L else 0L
        }
    }
    return total
}
