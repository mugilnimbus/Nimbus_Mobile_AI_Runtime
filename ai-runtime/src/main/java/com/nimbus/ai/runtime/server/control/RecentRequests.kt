package com.nimbus.ai.runtime.server.control

import com.nimbus.ai.runtime.control.RecentRequest
import com.nimbus.ai.runtime.control.recentRequest
import com.nimbus.ai.runtime.control.toJson
import org.json.JSONArray

/** The last requests, newest first, without any content. They outlive the server process, which ends when nobody needs it. */
internal class RecentRequests(stored: String?, private val save: (String) -> Unit) {
    private val requests = ArrayDeque<RecentRequest>()

    init {
        runCatching { JSONArray(stored ?: "[]").let { list -> repeat(list.length()) { requests += recentRequest(list.getJSONObject(it)) } } }
    }

    @Synchronized fun add(request: RecentRequest) {
        requests.addFirst(request)
        if (requests.size > KEPT) requests.removeLast()
        save(JSONArray(requests.map { it.toJson() }).toString())
    }

    @Synchronized fun list(): List<RecentRequest> = requests.toList()

    private companion object { const val KEPT = 50 }
}
