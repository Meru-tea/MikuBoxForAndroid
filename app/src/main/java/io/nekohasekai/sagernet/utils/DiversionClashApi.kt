package io.nekohasekai.sagernet.utils

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object DiversionClashApi {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    data class ProxyRuntimeState(
        val name: String,
        val type: String,
        val now: String?,
        val all: List<String>,
        val delayMs: Int,
    )

    data class RuntimeSnapshot(
        val proxies: Map<String, ProxyRuntimeState>,
        val tagToProxyId: Map<String, Long>,
    ) {
        fun resolveLeafTag(tag: String, maxDepth: Int = 4): String {
            var current = tag
            var depth = 0
            while (depth < maxDepth) {
                val state = proxies[current] ?: break
                val next = state.now?.takeIf { it.isNotBlank() } ?: break
                if (next == current) break
                current = next
                depth++
            }
            return current
        }

        fun resolveDelay(tag: String): Int {
            val direct = proxies[tag]?.delayMs ?: -1
            if (direct > 0) return direct
            val leaf = resolveLeafTag(tag)
            return proxies[leaf]?.delayMs ?: -1
        }

        fun isAutoModeActive(groupTag: String): Boolean {
            val now = proxies[groupTag]?.now ?: return false
            return now == "$groupTag-auto"
        }

        fun resolveDisplayLabel(tag: String, groupTag: String? = null): String {
            if (groupTag != null && tag == "$groupTag-auto") {
                val leaf = resolveLeafTag(tag)
                val leafLabel = resolveDisplayLabel(leaf, null)
                return if (leaf != tag && leafLabel.isNotBlank()) {
                    "${app.getString(R.string.diversion_auto_prefix)} · $leafLabel"
                } else {
                    app.getString(R.string.diversion_auto_prefix)
                }
            }
            val pid = tagToProxyId[tag]
            if (pid != null && pid > 0L) {
                ProfileManager.getProfile(pid)?.displayName()?.let { return it }
            }
            return when (tag) {
                "direct", "bypass" -> app.getString(R.string.route_bypass)
                "block" -> app.getString(R.string.route_block)
                "proxy" -> app.getString(R.string.diversion_target_default)
                else -> tag
            }
        }
    }

    fun isAvailable(): Boolean {
        return DataStore.serviceState.connected && DataStore.runtimeClashApiAddr.isNotBlank()
    }

    private fun baseUrl(): String? {
        val addr = DataStore.runtimeClashApiAddr.trim()
        if (addr.isEmpty()) return null
        return if (addr.startsWith("http://") || addr.startsWith("https://")) {
            addr.trimEnd('/')
        } else {
            "http://$addr"
        }
    }

    private fun Request.Builder.withAuth(): Request.Builder {
        val secret = DataStore.runtimeClashApiSecret
        if (secret.isNotBlank()) {
            header("Authorization", "Bearer $secret")
        }
        return this
    }

    private fun encodePathSegment(segment: String): String {
        return URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    }

    fun loadTagToProxyIdMap(): Map<String, Long> {
        val raw = DataStore.runtimeOutboundTagMap
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                result[k] = obj.optLong(k, 0L)
            }
            result
        }.getOrDefault(emptyMap())
    }

    suspend fun fetchSnapshot(): RuntimeSnapshot? = withContext(Dispatchers.IO) {
        val base = baseUrl() ?: return@withContext null
        val req = Request.Builder()
            .url("$base/proxies")
            .withAuth()
            .get()
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val root = JSONObject(body)
                val proxiesObj = root.optJSONObject("proxies") ?: return@withContext null
                val map = LinkedHashMap<String, ProxyRuntimeState>()
                val keys = proxiesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val item = proxiesObj.optJSONObject(key) ?: continue
                    val type = item.optString("type", "")
                    val now = item.optString("now", "").takeIf { it.isNotBlank() }
                    val allList = mutableListOf<String>()
                    val allArr = item.optJSONArray("all")
                    if (allArr != null) {
                        for (i in 0 until allArr.length()) {
                            allArr.optString(i)?.takeIf { it.isNotBlank() }?.let { allList.add(it) }
                        }
                    }
                    var delayMs = -1
                    val history = item.optJSONArray("history")
                    if (history != null && history.length() > 0) {
                        val latest = history.optJSONObject(history.length() - 1)
                        val d = latest?.optInt("delay", 0) ?: 0
                        if (d > 0) delayMs = d
                    }
                    map[key] = ProxyRuntimeState(
                        name = key,
                        type = type,
                        now = now,
                        all = allList,
                        delayMs = delayMs,
                    )
                }
                RuntimeSnapshot(map, loadTagToProxyIdMap())
            }
        } catch (e: Exception) {
            Logs.d("DiversionClashApi.fetchSnapshot failed: ${e.message}")
            null
        }
    }

    suspend fun selectOutbound(groupTag: String, targetTag: String): Boolean = withContext(Dispatchers.IO) {
        val base = baseUrl() ?: return@withContext false
        val payload = JSONObject().put("name", targetTag).toString()
        val req = Request.Builder()
            .url("$base/proxies/${encodePathSegment(groupTag)}")
            .withAuth()
            .put(payload.toRequestBody(JSON_MEDIA))
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                resp.isSuccessful
            }
        } catch (e: Exception) {
            Logs.w("DiversionClashApi.selectOutbound($groupTag -> $targetTag) failed", e)
            false
        }
    }

    suspend fun selectAndPersist(
        groupTag: String,
        targetTag: String,
        tagToProxyId: Map<String, Long> = loadTagToProxyIdMap(),
    ): Boolean {
        val ok = selectOutbound(groupTag, targetTag)
        if (!ok) return false
        withContext(Dispatchers.IO) {
            val proxyId = tagToProxyId[targetTag] ?: 0L
            val proxyEntity = if (proxyId > 0L) SagerDatabase.proxyDao.getById(proxyId) else null
            if (proxyEntity != null) {
                when {
                    groupTag.startsWith("sg-") -> {
                        val sgId = groupTag.removePrefix("sg-").toLongOrNull()
                        if (sgId != null) {
                            SagerDatabase.strategyGroupDao.getById(sgId)?.let { sg ->
                                sg.selectedProxyId = proxyEntity.id
                                sg.selectedProxyName = proxyEntity.displayName()
                                sg.selectedProxyUuid = proxyEntity.uuid
                                DiversionManager.updateStrategyGroup(sg)
                            }
                        }
                    }

                    groupTag.startsWith("pv-") -> {
                        val parts = groupTag.split("-")
                        val gid = parts.getOrNull(1)?.toLongOrNull()
                        if (gid != null) {
                            DiversionManager.setProviderSelection(gid, proxyEntity)
                        }
                    }
                }
            }
        }
        return true
    }

    suspend fun testNodeDelay(
        nodeTag: String,
        testUrl: String = DataStore.connectionTestURL,
        timeoutMs: Int = 5000,
    ): Int = withContext(Dispatchers.IO) {
        val base = baseUrl() ?: return@withContext -1
        val urlEncoded = URLEncoder.encode(testUrl, "UTF-8")
        val req = Request.Builder()
            .url("$base/proxies/${encodePathSegment(nodeTag)}/delay?timeout=$timeoutMs&url=$urlEncoded")
            .withAuth()
            .get()
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext -1
                val body = resp.body?.string() ?: return@withContext -1
                JSONObject(body).optInt("delay", -1)
            }
        } catch (e: Exception) {
            -1
        }
    }

    suspend fun testGroupDelay(
        groupTag: String,
        memberTags: List<String> = emptyList(),
        testUrl: String = DataStore.connectionTestURL,
        timeoutMs: Int = 5000,
    ): Map<String, Int> = withContext(Dispatchers.IO) {
        val base = baseUrl() ?: return@withContext emptyMap()
        val urlEncoded = URLEncoder.encode(testUrl, "UTF-8")
        val groupReq = Request.Builder()
            .url("$base/group/${encodePathSegment(groupTag)}/delay?timeout=$timeoutMs&url=$urlEncoded")
            .withAuth()
            .get()
            .build()
        try {
            client.newCall(groupReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()
                    if (!body.isNullOrBlank()) {
                        val obj = JSONObject(body)
                        val map = LinkedHashMap<String, Int>()
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val d = obj.optInt(k, -1)
                            if (d > 0) map[k] = d
                        }
                        if (map.isNotEmpty()) return@withContext map
                    }
                }
            }
        } catch (_: Exception) {
        }

        // Fallback: test member nodes concurrently with bounded semaphore
        val targets = memberTags.filter { !it.endsWith("-auto") }
        if (targets.isEmpty()) return@withContext emptyMap()
        val sem = Semaphore(6)
        coroutineScope {
            targets.map { tag ->
                async {
                    sem.withPermit {
                        tag to testNodeDelay(tag, testUrl, timeoutMs)
                    }
                }
            }.awaitAll().toMap()
        }
    }

    data class ConnectionItem(
        val id: String,
        val host: String,
        val destinationIP: String,
        val destinationPort: String,
        val network: String,
        val processPath: String,
        val uid: Int,
        val rule: String,
        val rulePayload: String,
        val chains: List<String>,
        val upload: Long,
        val download: Long,
        val start: String,
    ) {
        fun targetDisplay(): String {
            val h = host.ifBlank { destinationIP }
            return if (destinationPort.isNotBlank()) "$h:$destinationPort" else h
        }
    }

    data class ConnectionsSnapshot(
        val uploadTotal: Long,
        val downloadTotal: Long,
        val connections: List<ConnectionItem>,
    )

    data class TrafficGroupSummary(
        val groupKey: String,
        val displayName: String,
        val upload: Long,
        val download: Long,
        val connectionCount: Int,
    ) {
        val total: Long get() = upload + download
    }

    data class ExitIpInfo(
        val ip: String,
        val country: String,
        val city: String,
        val isp: String,
    ) {
        fun formatted(): String {
            val loc = listOf(country, city).filter { it.isNotBlank() }.joinToString(" · ")
            return buildString {
                append(ip)
                if (loc.isNotBlank()) append("\n").also { append(loc) }
                if (isp.isNotBlank()) append("\n").also { append(isp) }
            }
        }
    }

    suspend fun fetchConnections(): ConnectionsSnapshot? = withContext(Dispatchers.IO) {
        val base = baseUrl() ?: return@withContext null
        val req = Request.Builder()
            .url("$base/connections")
            .withAuth()
            .get()
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val root = JSONObject(body)
                val upTotal = root.optLong("uploadTotal", 0L)
                val downTotal = root.optLong("downloadTotal", 0L)
                val arr = root.optJSONArray("connections")
                val list = mutableListOf<ConnectionItem>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val c = arr.optJSONObject(i) ?: continue
                        val meta = c.optJSONObject("metadata") ?: JSONObject()
                        val chainsArr = c.optJSONArray("chains")
                        val chains = mutableListOf<String>()
                        if (chainsArr != null) {
                            for (j in 0 until chainsArr.length()) {
                                chainsArr.optString(j)?.takeIf { it.isNotBlank() }?.let { chains.add(it) }
                            }
                        }
                        list.add(
                            ConnectionItem(
                                id = c.optString("id", ""),
                                host = meta.optString("host", ""),
                                destinationIP = meta.optString("destinationIP", ""),
                                destinationPort = meta.optString("destinationPort", ""),
                                network = meta.optString("network", ""),
                                processPath = meta.optString("processPath", ""),
                                uid = meta.optInt("uid", -1),
                                rule = c.optString("rule", ""),
                                rulePayload = c.optString("rulePayload", ""),
                                chains = chains,
                                upload = c.optLong("upload", 0L),
                                download = c.optLong("download", 0L),
                                start = c.optString("start", ""),
                            )
                        )
                    }
                }
                ConnectionsSnapshot(upTotal, downTotal, list)
            }
        } catch (e: Exception) {
            Logs.d("DiversionClashApi.fetchConnections failed: ${e.message}")
            null
        }
    }

    suspend fun closeConnection(id: String): Boolean = withContext(Dispatchers.IO) {
        val base = baseUrl() ?: return@withContext false
        val req = Request.Builder()
            .url("$base/connections/${encodePathSegment(id)}")
            .withAuth()
            .delete()
            .build()
        runCatching { client.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
    }

    suspend fun closeAllConnections(): Boolean = withContext(Dispatchers.IO) {
        val base = baseUrl() ?: return@withContext false
        val req = Request.Builder()
            .url("$base/connections")
            .withAuth()
            .delete()
            .build()
        runCatching { client.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
    }

    fun resolveChainLabel(tag: String, snapshot: RuntimeSnapshot?): String {
        if (tag.startsWith("sg-")) {
            val sgId = tag.removePrefix("sg-").removeSuffix("-auto").toLongOrNull()
            if (sgId != null) {
                SagerDatabase.strategyGroupDao.getById(sgId)?.let { return it.displayName() }
            }
        }
        if (tag.startsWith("pv-")) {
            val gid = tag.split("-").getOrNull(1)?.toLongOrNull()
            if (gid != null) {
                SagerDatabase.groupDao.getById(gid)?.let { return it.displayName() }
            }
        }
        return snapshot?.resolveDisplayLabel(tag) ?: when (tag) {
            "direct", "bypass" -> app.getString(R.string.route_bypass)
            "block" -> app.getString(R.string.route_block)
            "proxy" -> app.getString(R.string.diversion_target_default)
            else -> tag
        }
    }

    fun aggregateTrafficByGroup(
        connSnap: ConnectionsSnapshot,
        runtimeSnap: RuntimeSnapshot?,
    ): List<TrafficGroupSummary> {
        val acc = LinkedHashMap<String, Triple<Long, Long, Int>>()
        for (c in connSnap.connections) {
            val primaryKey = c.chains.lastOrNull() ?: "proxy"
            val cur = acc[primaryKey] ?: Triple(0L, 0L, 0)
            acc[primaryKey] = Triple(cur.first + c.upload, cur.second + c.download, cur.third + 1)
        }
        return acc.entries.map { (k, v) ->
            TrafficGroupSummary(
                groupKey = k,
                displayName = resolveChainLabel(k, runtimeSnap),
                upload = v.first,
                download = v.second,
                connectionCount = v.third,
            )
        }.sortedByDescending { it.total }
    }

    suspend fun probeExitIp(): ExitIpInfo? = withContext(Dispatchers.IO) {
        val endpoints = listOf(
            "https://api.ip.sb/geoip",
            "http://ip-api.com/json/?fields=status,country,countryCode,regionName,city,isp,query"
        )
        for (url in endpoints) {
            val info = try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "curl/8.5.0")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    val obj = JSONObject(body)
                    val ip = obj.optString("ip", "").ifBlank { obj.optString("query", "") }
                    if (ip.isBlank()) return@use null
                    val country = obj.optString("country", "")
                    val city = obj.optString("city", "").ifBlank { obj.optString("regionName", "") }
                    val isp = obj.optString("isp", "").ifBlank { obj.optString("organization", "") }
                    ExitIpInfo(ip, country, city, isp)
                }
            } catch (_: Exception) {
                null
            }
            if (info != null) return@withContext info
        }
        null
    }

}
