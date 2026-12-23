package io.nekohasekai.sagernet.utils

import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.database.DiversionRule
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.ProxyStrategyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import org.json.JSONArray
import org.json.JSONObject

object DiversionBackupManager {

    private const val SCHEMA_VERSION = 1

    data class ImportResult(
        val importedStrategyGroups: Int,
        val importedRules: Int,
        val importedWifiScenes: Int,
        val unmatchedTargets: Int,
    )

    fun exportJson(sanitize: Boolean = false): String {
        val groups = SagerDatabase.groupDao.allGroups()
        val groupNameById = groups.associate { it.id to it.displayName() }
        val allProxies = SagerDatabase.proxyDao.getAll()
        val proxyById = allProxies.associateBy { it.id }

        val strategies = DiversionManager.getStrategyGroups()
        val rules = DiversionManager.getRules()
        val wifiScenes = DiversionManager.getWifiSceneRules()

        val root = JSONObject().apply {
            put("app", "MikuBoxForAndroid")
            put("schemaVersion", SCHEMA_VERSION)
            put("sanitized", sanitize)
            put("exportedAt", System.currentTimeMillis())
        }

        val sgArr = JSONArray()
        for (sg in strategies) {
            val obj = JSONObject().apply {
                if (!sanitize) put("id", sg.id)
                put("name", sg.name)
                put("enabled", sg.enabled)
                put("strategyType", sg.strategyType)
                put("includeFilter", sg.includeFilter)
                put("excludeFilter", sg.excludeFilter)
                put("intervalSec", sg.intervalSec)
                put("toleranceMs", sg.toleranceMs)
                put("interruptExistConnections", sg.interruptExistConnections)
                if (!sanitize) put("testUrl", sg.testUrl)

                val provNames = JSONArray()
                for (gid in sg.providerGroupIdList()) {
                    groupNameById[gid]?.let { provNames.put(it) }
                }
                put("providerNames", provNames)

                val extraNodes = JSONArray()
                for (pid in sg.extraProxyIdList()) {
                    val p = proxyById[pid] ?: continue
                    val nObj = JSONObject().apply {
                        put("name", p.displayName())
                        put("providerName", groupNameById[p.groupId].orEmpty())
                        if (!sanitize) put("uuid", p.uuid)
                    }
                    extraNodes.put(nObj)
                }
                put("extraNodes", extraNodes)

                if (sg.selectedProxyName.isNotBlank()) {
                    put("selectedProxyName", sg.selectedProxyName)
                }
                if (!sanitize && sg.selectedProxyUuid.isNotBlank()) {
                    put("selectedProxyUuid", sg.selectedProxyUuid)
                }
            }
            sgArr.put(obj)
        }
        root.put("strategyGroups", sgArr)

        val sgNameById = strategies.associate { it.id to it.name }
        val ruleArr = JSONArray()
        for (rule in rules) {
            val obj = JSONObject().apply {
                put("name", rule.name)
                put("enabled", rule.enabled)
                put("packages", JSONArray(rule.packages.toList().sorted()))
                put("domains", rule.domains)
                put("ip", rule.ip)
                put("outboundType", rule.outboundType)
                put("providerMode", rule.providerMode)
                put("strictMode", DiversionManager.isRuleStrictMode(rule.id))

                when (rule.outboundType) {
                    DiversionRule.TARGET_PROVIDER -> {
                        put("targetProviderName", groupNameById[rule.targetId].orEmpty())
                    }
                    DiversionRule.TARGET_STRATEGY_GROUP -> {
                        put("targetStrategyName", sgNameById[rule.targetId].orEmpty())
                    }
                    DiversionRule.TARGET_PROXY -> {
                        val p = proxyById[rule.targetId]
                        put("targetNodeName", p?.displayName() ?: rule.targetNameHint)
                        put("targetProviderName", p?.let { groupNameById[it.groupId] }.orEmpty())
                        if (!sanitize) {
                            put("targetNodeUuid", p?.uuid ?: rule.targetUuidHint)
                        }
                    }
                }
            }
            ruleArr.put(obj)
        }
        root.put("rules", ruleArr)

        if (!sanitize && wifiScenes.isNotEmpty()) {
            val wifiArr = JSONArray()
            for (w in wifiScenes) {
                wifiArr.put(JSONObject().apply {
                    put("ssid", w.ssid)
                    put("sceneMode", w.sceneMode)
                })
            }
            root.put("wifiScenes", wifiArr)
        }

        return root.toString(2)
    }

    fun importJson(raw: String, replaceExisting: Boolean = false): ImportResult {
        val root = JSONObject(raw)
        val allGroups: List<ProxyGroup> = SagerDatabase.groupDao.allGroups()
        val groupByName = allGroups.associateBy { it.displayName().lowercase() }
        val allProxies: List<ProxyEntity> = SagerDatabase.proxyDao.getAll()
        val proxiesByGroup = allProxies.groupBy { it.groupId }

        fun findProxy(name: String, uuid: String, providerName: String): ProxyEntity? {
            if (uuid.isNotBlank()) {
                allProxies.firstOrNull { it.uuid == uuid }?.let { return it }
            }
            val provId = groupByName[providerName.lowercase()]?.id
            if (provId != null && name.isNotBlank()) {
                proxiesByGroup[provId]?.firstOrNull { it.displayName() == name }?.let { return it }
            }
            if (name.isNotBlank()) {
                allProxies.firstOrNull { it.displayName() == name }?.let { return it }
            }
            return null
        }

        if (replaceExisting) {
            DiversionManager.getRules().forEach {
                DiversionManager.removeRuleStrictMode(it.id)
            }
            SagerDatabase.diversionRuleDao.reset()
            SagerDatabase.strategyGroupDao.reset()
        }

        val strategyIdByName = LinkedHashMap<String, Long>()
        SagerDatabase.strategyGroupDao.allGroups().forEach {
            if (it.name.isNotBlank()) strategyIdByName[it.name] = it.id
        }

        var importedSg = 0
        var unmatched = 0

        val sgArr = root.optJSONArray("strategyGroups") ?: JSONArray()
        for (i in 0 until sgArr.length()) {
            val obj = sgArr.optJSONObject(i) ?: continue
            val name = obj.optString("name", "")
            val provIds = mutableListOf<Long>()
            val provNames = obj.optJSONArray("providerNames") ?: JSONArray()
            for (j in 0 until provNames.length()) {
                val pn = provNames.optString(j, "").trim()
                val matched = groupByName[pn.lowercase()]
                if (matched != null) {
                    provIds.add(matched.id)
                } else if (pn.isNotEmpty()) {
                    unmatched++
                }
            }

            val extraIds = mutableListOf<Long>()
            val extraArr = obj.optJSONArray("extraNodes") ?: JSONArray()
            for (j in 0 until extraArr.length()) {
                val nObj = extraArr.optJSONObject(j) ?: continue
                val p = findProxy(
                    name = nObj.optString("name", ""),
                    uuid = nObj.optString("uuid", ""),
                    providerName = nObj.optString("providerName", ""),
                )
                if (p != null) {
                    extraIds.add(p.id)
                } else {
                    unmatched++
                }
            }

            val selName = obj.optString("selectedProxyName", "")
            val selUuid = obj.optString("selectedProxyUuid", "")
            val selProxy = if (selName.isNotBlank() || selUuid.isNotBlank()) {
                findProxy(selName, selUuid, "")
            } else null

            val sg = ProxyStrategyGroup(
                name = name,
                enabled = obj.optBoolean("enabled", true),
                strategyType = obj.optInt("strategyType", ProxyStrategyGroup.TYPE_URLTEST),
                providerGroupIds = provIds.distinct().joinToString(","),
                extraProxyIds = extraIds.distinct().joinToString(","),
                includeFilter = obj.optString("includeFilter", ""),
                excludeFilter = obj.optString("excludeFilter", ""),
                selectedProxyId = selProxy?.id ?: 0L,
                selectedProxyName = selProxy?.displayName() ?: selName,
                selectedProxyUuid = selProxy?.uuid ?: selUuid,
                testUrl = obj.optString("testUrl", ""),
                intervalSec = obj.optInt("intervalSec", ProxyStrategyGroup.DEFAULT_INTERVAL_SEC),
                toleranceMs = obj.optInt("toleranceMs", ProxyStrategyGroup.DEFAULT_TOLERANCE_MS),
                interruptExistConnections = obj.optBoolean("interruptExistConnections", true),
            )
            val created = DiversionManager.createStrategyGroup(sg)
            if (name.isNotBlank()) {
                strategyIdByName[name] = created.id
            }
            importedSg++
        }

        var importedRules = 0
        val ruleArr = root.optJSONArray("rules") ?: JSONArray()
        for (i in 0 until ruleArr.length()) {
            val obj = ruleArr.optJSONObject(i) ?: continue
            val pkgs = LinkedHashSet<String>()
            val pkgArr = obj.optJSONArray("packages") ?: JSONArray()
            for (j in 0 until pkgArr.length()) {
                pkgArr.optString(j, "").trim().takeIf { it.isNotEmpty() }?.let { pkgs.add(it) }
            }

            val outType = obj.optInt("outboundType", DiversionRule.TARGET_DEFAULT_PROXY)
            var targetId = 0L
            var nameHint = ""
            var uuidHint = ""

            when (outType) {
                DiversionRule.TARGET_PROVIDER -> {
                    val pName = obj.optString("targetProviderName", "")
                    val g = groupByName[pName.lowercase()]
                    if (g != null) {
                        targetId = g.id
                    } else if (pName.isNotBlank()) {
                        unmatched++
                    }
                }
                DiversionRule.TARGET_STRATEGY_GROUP -> {
                    val sName = obj.optString("targetStrategyName", "")
                    val sid = strategyIdByName[sName]
                    if (sid != null) {
                        targetId = sid
                    } else if (sName.isNotBlank()) {
                        unmatched++
                    }
                }
                DiversionRule.TARGET_PROXY -> {
                    val nName = obj.optString("targetNodeName", "")
                    val nUuid = obj.optString("targetNodeUuid", "")
                    val pName = obj.optString("targetProviderName", "")
                    nameHint = nName
                    uuidHint = nUuid
                    val p = findProxy(nName, nUuid, pName)
                    if (p != null) {
                        targetId = p.id
                    } else if (nName.isNotBlank()) {
                        unmatched++
                    }
                }
            }

            val rule = DiversionRule(
                name = obj.optString("name", ""),
                enabled = obj.optBoolean("enabled", true),
                packages = pkgs,
                domains = obj.optString("domains", ""),
                ip = obj.optString("ip", ""),
                outboundType = outType,
                targetId = targetId,
                providerMode = obj.optInt("providerMode", ProxyStrategyGroup.TYPE_URLTEST),
                targetNameHint = nameHint,
                targetUuidHint = uuidHint,
            )
            val createdRule = DiversionManager.createRule(rule)
            if (obj.optBoolean("strictMode", false)) {
                DiversionManager.setRuleStrictMode(createdRule.id, true)
            }
            importedRules++
        }

        var importedWifi = 0
        val wifiArr = root.optJSONArray("wifiScenes")
        if (wifiArr != null && wifiArr.length() > 0) {
            val currentWifi = if (replaceExisting) mutableListOf() else DiversionManager.getWifiSceneRules().toMutableList()
            val existingSsids = currentWifi.map { it.ssid }.toMutableSet()
            for (i in 0 until wifiArr.length()) {
                val wObj = wifiArr.optJSONObject(i) ?: continue
                val ssid = wObj.optString("ssid", "").trim()
                if (ssid.isNotEmpty() && ssid !in existingSsids) {
                    currentWifi.add(
                        DiversionManager.WifiSceneRule(
                            ssid = ssid,
                            sceneMode = wObj.optInt("sceneMode", DiversionManager.SCENE_NORMAL)
                        )
                    )
                    existingSsids.add(ssid)
                    importedWifi++
                }
            }
            DiversionManager.saveWifiSceneRules(currentWifi)
        }

        DiversionManager.notifyChanged()
        return ImportResult(
            importedStrategyGroups = importedSg,
            importedRules = importedRules,
            importedWifiScenes = importedWifi,
            unmatchedTargets = unmatched,
        )
    }
}
