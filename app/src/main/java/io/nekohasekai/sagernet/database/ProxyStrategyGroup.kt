package io.nekohasekai.sagernet.database

import android.os.Parcelable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Update
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.app
import kotlinx.parcelize.Parcelize
import moe.matsuri.nb4a.proxy.config.ConfigBean

@Entity(tableName = "proxy_strategy_groups")
@Parcelize
data class ProxyStrategyGroup(
    @PrimaryKey(autoGenerate = true) var id: Long = 0L,
    var name: String = "",
    var userOrder: Long = 0L,
    var enabled: Boolean = true,
    var strategyType: Int = TYPE_SELECTOR,
    var providerGroupIds: String = "",
    var extraProxyIds: String = "",
    var includeFilter: String = "",
    var excludeFilter: String = "",
    var selectedProxyId: Long = 0L,
    var selectedProxyName: String = "",
    var selectedProxyUuid: String = "",
    var testUrl: String = "",
    var intervalSec: Int = DEFAULT_INTERVAL_SEC,
    var toleranceMs: Int = DEFAULT_TOLERANCE_MS,
    @ColumnInfo(defaultValue = "1")
    var interruptExistConnections: Boolean = true,
) : Parcelable {

    companion object {
        const val TYPE_SELECTOR = 0
        const val TYPE_URLTEST = 1
        const val TYPE_FAILOVER = 2

        const val DEFAULT_INTERVAL_SEC = 300
        const val DEFAULT_TOLERANCE_MS = 50
        const val FAILOVER_TOLERANCE_MS = 5000

        fun providerOutboundTag(groupId: Long, mode: Int): String = "pv-$groupId-$mode"

        fun strategyTypeLabel(type: Int): String = when (type) {
            TYPE_URLTEST -> app.getString(R.string.diversion_mode_urltest)
            TYPE_FAILOVER -> app.getString(R.string.diversion_mode_failover)
            else -> app.getString(R.string.diversion_mode_selector)
        }

        fun filterProxies(
            proxies: List<ProxyEntity>,
            includeFilter: String,
            excludeFilter: String,
        ): List<ProxyEntity> {
            val inc = includeFilter.trim()
            val exc = excludeFilter.trim()
            val incRegex = inc.takeIf { it.isNotEmpty() }?.let { compileSafeRegex(it) }
            val excRegex = exc.takeIf { it.isNotEmpty() }?.let { compileSafeRegex(it) }
            val incTerms = if (inc.isNotEmpty() && incRegex == null) {
                inc.split("|", ",", "\n").map { it.trim() }.filter { it.isNotEmpty() }
            } else emptyList()
            val excTerms = if (exc.isNotEmpty() && excRegex == null) {
                exc.split("|", ",", "\n").map { it.trim() }.filter { it.isNotEmpty() }
            } else emptyList()

            return proxies.filter { entity ->
                val bean = runCatching { entity.requireBean() }.getOrNull() ?: return@filter false
                // Full custom sing-box configs cannot be nested inside selector/urltest
                if (bean is ConfigBean && bean.type == 0) return@filter false

                val displayName = entity.displayName()
                val included = when {
                    inc.isEmpty() -> true
                    incRegex != null -> incRegex.containsMatchIn(displayName)
                    else -> incTerms.any { displayName.contains(it, ignoreCase = true) }
                }
                if (!included) return@filter false

                val excluded = when {
                    exc.isEmpty() -> false
                    excRegex != null -> excRegex.containsMatchIn(displayName)
                    else -> excTerms.any { displayName.contains(it, ignoreCase = true) }
                }
                !excluded
            }
        }

        private fun compileSafeRegex(pattern: String): Regex? {
            return runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
        }
    }

    fun outboundTag(): String = "sg-$id"

    fun isPureMultiNodeGroup(): Boolean =
        providerGroupIds.isBlank() && extraProxyIds.isNotBlank()

    fun displayName(): String = name.takeIf { it.isNotBlank() }
        ?: app.getString(R.string.diversion_strategy_default_name, id)

    fun providerGroupIdList(): List<Long> = providerGroupIds
        .split(",")
        .mapNotNull { it.trim().toLongOrNull() }
        .distinct()

    fun setProviderGroupIdList(ids: Collection<Long>) {
        providerGroupIds = ids.distinct().joinToString(",")
    }

    fun extraProxyIdList(): List<Long> = extraProxyIds
        .split(",")
        .mapNotNull { it.trim().toLongOrNull() }
        .distinct()

    fun setExtraProxyIdList(ids: Collection<Long>) {
        extraProxyIds = ids.distinct().joinToString(",")
    }

    fun resolveCandidateProxies(
        proxiesByGroup: Map<Long, List<ProxyEntity>>? = null,
        proxiesById: Map<Long, ProxyEntity>? = null,
    ): List<ProxyEntity> {
        val providerOrdered = LinkedHashMap<Long, ProxyEntity>()
        for (gid in providerGroupIdList()) {
            val list = proxiesByGroup?.get(gid) ?: SagerDatabase.proxyDao.getByGroup(gid)
            for (entity in list) {
                providerOrdered.putIfAbsent(entity.id, entity)
            }
        }
        val result = LinkedHashMap<Long, ProxyEntity>()
        for (entity in filterProxies(providerOrdered.values.toList(), includeFilter, excludeFilter)) {
            result.putIfAbsent(entity.id, entity)
        }
        val extraIds = extraProxyIdList()
        if (extraIds.isNotEmpty()) {
            val extras = if (proxiesById != null) {
                extraIds.mapNotNull { proxiesById[it] }
            } else {
                SagerDatabase.proxyDao.getEntities(extraIds)
            }
            val extrasMap = extras.associateBy { it.id }
            for (pid in extraIds) {
                val entity = extrasMap[pid] ?: continue
                val bean = runCatching { entity.requireBean() }.getOrNull() ?: continue
                if (bean is ConfigBean && bean.type == 0) continue
                result.putIfAbsent(entity.id, entity)
            }
        }
        return result.values.toList()
    }

    fun resolveSelectedProxy(candidates: List<ProxyEntity>): ProxyEntity? {
        if (candidates.isEmpty()) return null
        if (selectedProxyId > 0L) {
            candidates.firstOrNull { it.id == selectedProxyId }?.let { return it }
        }
        if (selectedProxyUuid.isNotBlank()) {
            candidates.firstOrNull { it.uuid == selectedProxyUuid }?.let { return it }
        }
        if (selectedProxyName.isNotBlank()) {
            candidates.firstOrNull { it.displayName() == selectedProxyName }?.let { return it }
        }
        return candidates.firstOrNull()
    }

    fun effectiveTestUrl(): String = testUrl.takeIf { it.isNotBlank() } ?: DataStore.connectionTestURL

    fun effectiveTolerance(): Int = when (strategyType) {
        TYPE_FAILOVER -> FAILOVER_TOLERANCE_MS
        else -> toleranceMs.coerceAtLeast(10)
    }

    fun effectiveIntervalSec(): Int = intervalSec.coerceAtLeast(30)

    @androidx.room.Dao
    interface Dao {
        @Query("SELECT * FROM proxy_strategy_groups ORDER BY userOrder")
        fun allGroups(): List<ProxyStrategyGroup>

        @Query("SELECT * FROM proxy_strategy_groups WHERE enabled = :enabled ORDER BY userOrder")
        fun enabledGroups(enabled: Boolean = true): List<ProxyStrategyGroup>

        @Query("SELECT MAX(userOrder) + 1 FROM proxy_strategy_groups")
        fun nextOrder(): Long?

        @Query("SELECT * FROM proxy_strategy_groups WHERE id = :id")
        fun getById(id: Long): ProxyStrategyGroup?

        @Query("DELETE FROM proxy_strategy_groups WHERE id = :id")
        fun deleteById(id: Long): Int

        @Delete
        fun deleteGroup(group: ProxyStrategyGroup)

        @Delete
        fun deleteGroups(groups: List<ProxyStrategyGroup>)

        @Insert
        fun createGroup(group: ProxyStrategyGroup): Long

        @Update
        fun updateGroup(group: ProxyStrategyGroup)

        @Update
        fun updateGroups(groups: List<ProxyStrategyGroup>)

        @Query("DELETE FROM proxy_strategy_groups")
        fun reset()

        @Insert
        fun insert(groups: List<ProxyStrategyGroup>)
    }
}
