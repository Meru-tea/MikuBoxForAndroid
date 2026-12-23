package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.utils.PackageCache
import moe.matsuri.nb4a.utils.listByLineOrComma
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

object DiversionManager {

    interface Listener {
        fun onDiversionDataChanged()
    }

    data class ProviderSelection(
        val proxyId: Long = 0L,
        val proxyName: String = "",
        val proxyUuid: String = "",
    )

    data class PresetTemplate(
        val id: String,
        val titleRes: Int,
        val descRes: Int,
        val defaultOutboundType: Int,
        val candidatePackages: List<String>,
        val domains: String,
        val ip: String = "",
    )

    val PRESETS: List<PresetTemplate> = listOf(
        PresetTemplate(
            id = "ai",
            titleRes = R.string.diversion_preset_ai_title,
            descRes = R.string.diversion_preset_ai_desc,
            defaultOutboundType = DiversionRule.TARGET_DEFAULT_PROXY,
            candidatePackages = listOf(
                "com.openai.chatgpt",
                "com.anthropic.claude",
                "com.google.android.apps.bard",
                "ai.perplexity.app.android",
                "com.poe.android",
                "com.x.grok",
            ),
            domains = listOf(
                "geosite:openai",
                "geosite:anthropic",
                "domain:chatgpt.com",
                "domain:oaistatic.com",
                "domain:oaiusercontent.com",
                "domain:claude.ai",
                "domain:gemini.google.com",
                "domain:perplexity.ai",
            ).joinToString("\n"),
        ),
        PresetTemplate(
            id = "streaming",
            titleRes = R.string.diversion_preset_streaming_title,
            descRes = R.string.diversion_preset_streaming_desc,
            defaultOutboundType = DiversionRule.TARGET_DEFAULT_PROXY,
            candidatePackages = listOf(
                "com.google.android.youtube",
                "com.netflix.mediaclient",
                "com.disney.disneyplus",
                "com.spotify.music",
                "com.zhiliaoapp.musically",
                "com.ss.android.ugc.trill",
                "tv.twitch.android.app",
            ),
            domains = listOf(
                "geosite:youtube",
                "geosite:netflix",
                "geosite:disney",
                "geosite:spotify",
                "geosite:tiktok",
            ).joinToString("\n"),
        ),
        PresetTemplate(
            id = "social",
            titleRes = R.string.diversion_preset_social_title,
            descRes = R.string.diversion_preset_social_desc,
            defaultOutboundType = DiversionRule.TARGET_DEFAULT_PROXY,
            candidatePackages = listOf(
                "org.telegram.messenger",
                "org.telegram.messenger.web",
                "tw.nekomimi.nekogram",
                "com.twitter.android",
                "com.discord",
                "com.instagram.android",
                "com.reddit.frontpage",
                "com.whatsapp",
            ),
            domains = listOf(
                "geosite:telegram",
                "geosite:twitter",
                "domain:discord.com",
                "domain:discordapp.com",
            ).joinToString("\n"),
        ),
        PresetTemplate(
            id = "cn_direct",
            titleRes = R.string.diversion_preset_cn_direct_title,
            descRes = R.string.diversion_preset_cn_direct_desc,
            defaultOutboundType = DiversionRule.TARGET_DIRECT,
            candidatePackages = listOf(
                "com.tencent.mm",
                "com.eg.android.AlipayGphone",
                "com.taobao.taobao",
                "com.jingdong.app.mall",
                "tv.danmaku.bili",
                "com.ss.android.ugc.aweme",
                "com.tencent.mobileqq",
                "com.sankuai.meituan",
                "com.xingin.xhs",
                "com.xunmeng.pinduoduo",
                "com.netease.cloudmusic",
                "com.autonavi.minimap",
                "com.baidu.BaiduMap",
                "com.zhihu.android",
                "com.sina.weibo",
            ),
            domains = "",
        ),
    )

    private val listeners = CopyOnWriteArraySet<Listener>()

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun notifyChanged() {
        for (l in listeners) {
            l.onDiversionDataChanged()
        }
    }

    // --- DiversionRule CRUD ---

    fun getRules(): List<DiversionRule> = SagerDatabase.diversionRuleDao.allRules()

    fun getEnabledRules(): List<DiversionRule> = SagerDatabase.diversionRuleDao.enabledRules(true)

    fun createRule(rule: DiversionRule): DiversionRule {
        if (rule.userOrder == 0L) {
            rule.userOrder = SagerDatabase.diversionRuleDao.nextOrder() ?: 1L
        }
        rule.id = SagerDatabase.diversionRuleDao.createRule(rule)
        notifyChanged()
        return rule
    }

    fun updateRule(rule: DiversionRule) {
        SagerDatabase.diversionRuleDao.updateRule(rule)
        notifyChanged()
    }

    fun updateRules(rules: List<DiversionRule>) {
        SagerDatabase.diversionRuleDao.updateRules(rules)
        notifyChanged()
    }

    fun deleteRule(rule: DiversionRule) {
        SagerDatabase.diversionRuleDao.deleteRule(rule)
        notifyChanged()
    }

    fun deleteRules(rules: List<DiversionRule>) {
        SagerDatabase.diversionRuleDao.deleteRules(rules)
        notifyChanged()
    }

    fun createRuleFromPreset(preset: PresetTemplate): DiversionRule {
        PackageCache.awaitLoadSync()
        val installed = PackageCache.installedPackages.keys
        val matchedPackages = preset.candidatePackages.filter { it in installed }.toSet()
        // For pure-app presets like CN Direct, include matched installed apps; if none matched, keep candidate list empty so user can pick.
        val rule = DiversionRule(
            name = app.getString(preset.titleRes),
            enabled = true,
            packages = matchedPackages,
            domains = preset.domains,
            ip = preset.ip,
            outboundType = preset.defaultOutboundType,
        )
        return createRule(rule)
    }

    // --- ProxyStrategyGroup CRUD ---

    fun getStrategyGroups(): List<ProxyStrategyGroup> = SagerDatabase.strategyGroupDao.allGroups()

    fun getEnabledStrategyGroups(): List<ProxyStrategyGroup> =
        SagerDatabase.strategyGroupDao.enabledGroups(true)

    fun createStrategyGroup(group: ProxyStrategyGroup): ProxyStrategyGroup {
        if (group.userOrder == 0L) {
            group.userOrder = SagerDatabase.strategyGroupDao.nextOrder() ?: 1L
        }
        group.id = SagerDatabase.strategyGroupDao.createGroup(group)
        notifyChanged()
        return group
    }

    fun updateStrategyGroup(group: ProxyStrategyGroup) {
        SagerDatabase.strategyGroupDao.updateGroup(group)
        notifyChanged()
    }

    fun deleteStrategyGroup(group: ProxyStrategyGroup) {
        SagerDatabase.strategyGroupDao.deleteGroup(group)
        notifyChanged()
    }

    // --- Provider-level selection persistence (shared across :bg and main process via PublicDatabase) ---

    private fun providerSelKey(groupId: Long) = "diversion_provider_sel_$groupId"

    fun getProviderSelection(groupId: Long): ProviderSelection {
        val raw = DataStore.configurationStore.getString(providerSelKey(groupId))
        if (raw.isNullOrBlank()) return ProviderSelection()
        return runCatching {
            val obj = JSONObject(raw)
            ProviderSelection(
                proxyId = obj.optLong("id", 0L),
                proxyName = obj.optString("name", ""),
                proxyUuid = obj.optString("uuid", ""),
            )
        }.getOrDefault(ProviderSelection())
    }

    fun setProviderSelection(groupId: Long, proxy: ProxyEntity) {
        val obj = JSONObject().apply {
            put("id", proxy.id)
            put("name", proxy.displayName())
            put("uuid", proxy.uuid)
        }
        DataStore.configurationStore.putString(providerSelKey(groupId), obj.toString())
        notifyChanged()
    }

    fun resolveProviderSelectedProxy(groupId: Long, candidates: List<ProxyEntity>): ProxyEntity? {
        if (candidates.isEmpty()) return null
        val sel = getProviderSelection(groupId)
        if (sel.proxyId > 0L) {
            candidates.firstOrNull { it.id == sel.proxyId }?.let { return it }
        }
        if (sel.proxyUuid.isNotBlank()) {
            candidates.firstOrNull { it.uuid == sel.proxyUuid }?.let { return it }
        }
        if (sel.proxyName.isNotBlank()) {
            candidates.firstOrNull { it.displayName() == sel.proxyName }?.let { return it }
        }
        return candidates.firstOrNull()
    }

    // --- Subscription Refresh Reconciliation ---

    fun reconcileAfterGroupUpdate(groupId: Long) {
        val groupProxies = ProxyStrategyGroup.filterProxies(
            SagerDatabase.proxyDao.getByGroup(groupId), "", ""
        )
        if (groupProxies.isEmpty()) return

        // 1. Reconcile provider-level selection
        val currentProvSel = getProviderSelection(groupId)
        if (currentProvSel.proxyId > 0L || currentProvSel.proxyName.isNotBlank() || currentProvSel.proxyUuid.isNotBlank()) {
            val resolved = resolveProviderSelectedProxy(groupId, groupProxies)
            if (resolved != null && resolved.id != currentProvSel.proxyId) {
                setProviderSelection(groupId, resolved)
            }
        }

        // 2. Reconcile strategy groups referencing this provider
        val allStrategyGroups = SagerDatabase.strategyGroupDao.allGroups()
        for (sg in allStrategyGroups) {
            if (groupId in sg.providerGroupIdList()) {
                val candidates = sg.resolveCandidateProxies()
                val resolved = sg.resolveSelectedProxy(candidates)
                if (resolved != null && (resolved.id != sg.selectedProxyId || resolved.displayName() != sg.selectedProxyName)) {
                    sg.selectedProxyId = resolved.id
                    sg.selectedProxyName = resolved.displayName()
                    sg.selectedProxyUuid = resolved.uuid
                    SagerDatabase.strategyGroupDao.updateGroup(sg)
                }
            }
        }

        // 3. Reconcile single-node diversion rules whose node belonged to this group or disappeared
        val allRules = SagerDatabase.diversionRuleDao.allRules()
        for (rule in allRules) {
            if (rule.outboundType == DiversionRule.TARGET_PROXY && rule.targetId > 0L) {
                val existing = SagerDatabase.proxyDao.getById(rule.targetId)
                if (existing == null) {
                    val matched = groupProxies.firstOrNull {
                        rule.targetUuidHint.isNotBlank() && it.uuid == rule.targetUuidHint
                    } ?: groupProxies.firstOrNull {
                        rule.targetNameHint.isNotBlank() && it.displayName() == rule.targetNameHint
                    }
                    if (matched != null) {
                        rule.targetId = matched.id
                        rule.targetNameHint = matched.displayName()
                        rule.targetUuidHint = matched.uuid
                        SagerDatabase.diversionRuleDao.updateRule(rule)
                    }
                }
            }
        }

        notifyChanged()
    }

    // --- Conflict detection with legacy Per-App VPN (VpnService) ---

    fun getAllEnabledDiversionPackages(): Set<String> {
        val result = LinkedHashSet<String>()
        for (rule in getEnabledRules()) {
            result.addAll(rule.packages)
        }
        return result
    }

    /**
     * Returns packages in [rule] that would have been excluded from TUN by legacy Per-App VPN
     * settings (VpnService auto-overrides them into TUN, and UI shows a warning badge).
     */
    fun getLegacyVpnConflictPackages(rule: DiversionRule): Set<String> {
        if (!DataStore.proxyApps || rule.packages.isEmpty()) return emptySet()
        val individual = DataStore.individual.split('\n').filter { it.isNotBlank() }.toSet()
        return if (DataStore.bypass) {
            rule.packages.intersect(individual)
        } else {
            rule.packages.subtract(individual)
        }
    }

    /**
     * Finds pure-app diversion rules that already contain any package from [packages],
     * excluding [excludeRuleId].
     */
    fun findPureAppConflicts(
        packages: Set<String>,
        excludeRuleId: Long = 0L,
    ): Map<DiversionRule, Set<String>> {
        if (packages.isEmpty()) return emptyMap()
        val conflicts = LinkedHashMap<DiversionRule, Set<String>>()
        for (existing in getRules()) {
            if (existing.id == excludeRuleId) continue
            if (!existing.isPureAppRule()) continue
            val overlap = existing.packages.intersect(packages)
            if (overlap.isNotEmpty()) {
                conflicts[existing] = overlap
            }
        }
        return conflicts
    }

    /**
     * Counts currently active diversion rules + referenced strategy groups/providers for StatsBar / UI summary.
     */
    fun activeDiversionCount(): Int {
        return getEnabledRules().count { it.hasConditions() }
    }

    fun hasActiveDiversionHotSwitchTargets(): Boolean {
        val rules = getEnabledRules().filter { it.hasConditions() }
        if (rules.any {
                it.outboundType == DiversionRule.TARGET_PROVIDER ||
                    it.outboundType == DiversionRule.TARGET_STRATEGY_GROUP
            }
        ) return true
        return getEnabledStrategyGroups().isNotEmpty()
    }

    // --- Diversion Scene Modes (NORMAL / STRICT / BYPASS) ---

    const val SCENE_NORMAL = 0
    const val SCENE_STRICT = 1
    const val SCENE_BYPASS = 2

    fun sceneLabel(scene: Int): String = when (scene) {
        SCENE_STRICT -> app.getString(R.string.diversion_scene_strict)
        SCENE_BYPASS -> app.getString(R.string.diversion_scene_bypass)
        else -> app.getString(R.string.diversion_scene_normal)
    }

    fun nextSceneMode(current: Int): Int = when (current) {
        SCENE_NORMAL -> SCENE_STRICT
        SCENE_STRICT -> SCENE_BYPASS
        else -> SCENE_NORMAL
    }

    // --- Per-rule Strict / Fail-Closed Mode (stored in configurationStore, zero DB migration) ---

    private fun strictRuleKey(ruleId: Long) = "diversion_rule_strict_$ruleId"

    fun isRuleStrictMode(ruleId: Long): Boolean {
        if (ruleId <= 0L) return false
        return DataStore.configurationStore.getBoolean(strictRuleKey(ruleId), false)
    }

    fun setRuleStrictMode(ruleId: Long, enabled: Boolean) {
        if (ruleId <= 0L) return
        DataStore.configurationStore.putBoolean(strictRuleKey(ruleId), enabled)
        notifyChanged()
    }

    fun removeRuleStrictMode(ruleId: Long) {
        if (ruleId <= 0L) return
        DataStore.configurationStore.putBoolean(strictRuleKey(ruleId), false)
    }

    // --- Wi-Fi SSID Automatic Scene Switching ---

    data class WifiSceneRule(
        val ssid: String,
        val sceneMode: Int,
    )

    fun getWifiSceneRules(): List<WifiSceneRule> {
        val raw = DataStore.diversionWifiScenesJson
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<WifiSceneRule>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val ssid = obj.optString("ssid", "").trim()
                if (ssid.isNotEmpty()) {
                    list.add(WifiSceneRule(ssid, obj.optInt("sceneMode", SCENE_NORMAL)))
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    fun saveWifiSceneRules(rules: List<WifiSceneRule>) {
        val arr = JSONArray()
        for (r in rules) {
            val ssid = r.ssid.trim()
            if (ssid.isEmpty()) continue
            arr.put(JSONObject().apply {
                put("ssid", ssid)
                put("sceneMode", r.sceneMode)
            })
        }
        DataStore.diversionWifiScenesJson = arr.toString()
        notifyChanged()
    }

    fun resolveSceneForNetwork(isWifi: Boolean, ssid: String?): Int? {
        if (!DataStore.diversionWifiAutoEnabled) return null
        if (isWifi) {
            val clean = ssid?.trim()?.removeSurrounding("\"")?.takeIf {
                it.isNotEmpty() && it != "<unknown ssid>"
            } ?: return null
            val matched = getWifiSceneRules().firstOrNull {
                it.ssid.equals(clean, ignoreCase = true)
            }
            if (matched != null) return matched.sceneMode
        }
        return DataStore.diversionWifiCellularScene
    }

    // --- Offline Route Simulator (Route Tester) ---

    data class RouteTestResult(
        val matchedRule: DiversionRule?,
        val matchReason: String,
        val resolvedOutboundLabel: String,
        val strictFailClosed: Boolean,
        val sceneBypassed: Boolean,
    )

    fun simulateRoute(
        packageName: String?,
        domain: String?,
        ip: String?,
    ): RouteTestResult {
        val scene = DataStore.diversionSceneMode
        if (scene == SCENE_BYPASS) {
            return RouteTestResult(
                matchedRule = null,
                matchReason = app.getString(R.string.diversion_tester_scene_bypassed),
                resolvedOutboundLabel = app.getString(R.string.diversion_target_default),
                strictFailClosed = false,
                sceneBypassed = true,
            )
        }
        val cleanPkg = packageName?.trim().orEmpty()
        val cleanDomain = domain?.trim()?.lowercase().orEmpty()
        val cleanIp = ip?.trim().orEmpty()

        val rules = getEnabledRules().filter { it.hasConditions() }
        for (rule in rules) {
            val reasons = mutableListOf<String>()

            // 1. Package condition
            if (rule.packages.isNotEmpty()) {
                if (cleanPkg.isEmpty() || cleanPkg !in rule.packages) continue
                reasons.add("App: $cleanPkg")
            }

            // 2. Domain condition
            if (rule.domains.isNotBlank()) {
                if (cleanDomain.isEmpty()) continue
                val matchedEntry = matchDomainRule(cleanDomain, rule.domains.listByLineOrComma())
                    ?: continue
                reasons.add("Domain: $matchedEntry")
            }

            // 3. IP condition
            if (rule.ip.isNotBlank()) {
                if (cleanIp.isEmpty()) continue
                val matchedIp = matchIpRule(cleanIp, rule.ip.listByLineOrComma())
                    ?: continue
                reasons.add("IP: $matchedIp")
            }

            val isStrict = scene == SCENE_STRICT || isRuleStrictMode(rule.id)
            val targetHasNodes = checkRuleHasAvailableNodes(rule)
            val failClosed = isStrict && !targetHasNodes &&
                rule.outboundType in listOf(
                    DiversionRule.TARGET_PROVIDER,
                    DiversionRule.TARGET_STRATEGY_GROUP,
                    DiversionRule.TARGET_PROXY
                )
            val outboundLabel = if (failClosed) {
                "${app.getString(R.string.route_block)} (${app.getString(R.string.diversion_strict_badge)})"
            } else {
                rule.displayTarget()
            }
            return RouteTestResult(
                matchedRule = rule,
                matchReason = reasons.joinToString(" AND "),
                resolvedOutboundLabel = outboundLabel,
                strictFailClosed = failClosed,
                sceneBypassed = false,
            )
        }

        return RouteTestResult(
            matchedRule = null,
            matchReason = app.getString(R.string.diversion_tester_no_match_reason),
            resolvedOutboundLabel = app.getString(R.string.diversion_target_default),
            strictFailClosed = false,
            sceneBypassed = false,
        )
    }

    private fun checkRuleHasAvailableNodes(rule: DiversionRule): Boolean = when (rule.outboundType) {
        DiversionRule.TARGET_PROXY -> SagerDatabase.proxyDao.getById(rule.targetId) != null
        DiversionRule.TARGET_PROVIDER -> ProxyStrategyGroup.filterProxies(
            SagerDatabase.proxyDao.getByGroup(rule.targetId), "", ""
        ).isNotEmpty()
        DiversionRule.TARGET_STRATEGY_GROUP -> SagerDatabase.strategyGroupDao.getById(rule.targetId)
            ?.resolveCandidateProxies()?.isNotEmpty() == true
        else -> true
    }

    private fun matchDomainRule(host: String, entries: List<String>): String? {
        for (raw in entries) {
            val e = raw.trim()
            if (e.isEmpty()) continue
            val lower = e.lowercase()
            when {
                lower.startsWith("full:") -> {
                    val v = lower.removePrefix("full:")
                    if (host == v) return e
                }
                lower.startsWith("domain:") -> {
                    val v = lower.removePrefix("domain:")
                    if (host == v || host.endsWith(".$v")) return e
                }
                lower.startsWith("keyword:") -> {
                    val v = lower.removePrefix("keyword:")
                    if (v.isNotEmpty() && host.contains(v)) return e
                }
                lower.startsWith("regexp:") -> {
                    val v = e.substringAfter(":")
                    if (runCatching { Regex(v, RegexOption.IGNORE_CASE).containsMatchIn(host) }.getOrDefault(false)) {
                        return e
                    }
                }
                lower.startsWith("geosite:") -> {
                    val tag = lower.removePrefix("geosite:")
                    if (tag.isNotEmpty() && host.contains(tag)) return "$e (approx)"
                }
                else -> {
                    if (host == lower || host.endsWith(".$lower")) return e
                }
            }
        }
        return null
    }

    private fun matchIpRule(ip: String, entries: List<String>): String? {
        for (raw in entries) {
            val e = raw.trim()
            if (e.isEmpty()) continue
            if (e.equals(ip, ignoreCase = true)) return e
            if (e.contains("/") && isIpInCidr(ip, e)) return e
        }
        return null
    }

    private fun isIpInCidr(ip: String, cidr: String): Boolean {
        return runCatching {
            val parts = cidr.split("/")
            if (parts.size != 2) return false
            val prefix = parts[1].toInt()
            val ipBytes = java.net.InetAddress.getByName(ip).address
            val netBytes = java.net.InetAddress.getByName(parts[0]).address
            if (ipBytes.size != netBytes.size) return false
            val fullBytes = prefix / 8
            val remBits = prefix % 8
            for (i in 0 until fullBytes) {
                if (ipBytes[i] != netBytes[i]) return false
            }
            if (remBits > 0 && fullBytes < ipBytes.size) {
                val mask = (0xFF shl (8 - remBits)) and 0xFF
                if ((ipBytes[fullBytes].toInt() and mask) != (netBytes[fullBytes].toInt() and mask)) {
                    return false
                }
            }
            true
        }.getOrDefault(false)
    }

}
