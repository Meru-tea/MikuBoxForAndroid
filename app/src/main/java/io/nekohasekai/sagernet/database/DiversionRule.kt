package io.nekohasekai.sagernet.database

import android.os.Parcelable
import androidx.room.ColumnInfo
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.TypeConverters
import androidx.room.Update
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.app
import kotlinx.parcelize.Parcelize
import moe.matsuri.nb4a.utils.listByLineOrComma

@Entity(tableName = "diversion_rules")
@Parcelize
@TypeConverters(StringCollectionConverter::class)
data class DiversionRule(
    @PrimaryKey(autoGenerate = true) var id: Long = 0L,
    var name: String = "",
    var userOrder: Long = 0L,
    var enabled: Boolean = true,
    var packages: Set<String> = emptySet(),
    var domains: String = "",
    var ip: String = "",
    var outboundType: Int = TARGET_DEFAULT_PROXY,
    var targetId: Long = 0L,
    var providerMode: Int = ProxyStrategyGroup.TYPE_URLTEST,
    @ColumnInfo(defaultValue = "")
    var targetNameHint: String = "",
    @ColumnInfo(defaultValue = "")
    var targetUuidHint: String = "",
) : Parcelable {

    companion object {
        const val TARGET_DEFAULT_PROXY = 0
        const val TARGET_DIRECT = 1
        const val TARGET_BLOCK = 2
        const val TARGET_PROXY = 3
        const val TARGET_PROVIDER = 4
        const val TARGET_STRATEGY_GROUP = 5
    }

    fun isPureAppRule(): Boolean = packages.isNotEmpty() && domains.isBlank() && ip.isBlank()

    fun isHybridRule(): Boolean = packages.isNotEmpty() && (domains.isNotBlank() || ip.isNotBlank())

    fun hasConditions(): Boolean = packages.isNotEmpty() || domains.isNotBlank() || ip.isNotBlank()

    fun displayName(): String = name.takeIf { it.isNotBlank() }
        ?: app.getString(R.string.diversion_rule_default_name, id)

    fun mkSummary(): String {
        val parts = mutableListOf<String>()
        if (packages.isNotEmpty()) {
            parts.add(app.getString(R.string.apps_message, packages.size))
        }
        val domainCount = domains.takeIf { it.isNotBlank() }?.listByLineOrComma()?.size ?: 0
        if (domainCount > 0) {
            parts.add(app.getString(R.string.diversion_domains_count, domainCount))
        }
        val ipCount = ip.takeIf { it.isNotBlank() }?.listByLineOrComma()?.size ?: 0
        if (ipCount > 0) {
            parts.add(app.getString(R.string.diversion_ips_count, ipCount))
        }
        return if (parts.isEmpty()) {
            app.getString(R.string.diversion_no_conditions)
        } else {
            val sep = if (isHybridRule()) " • AND • " else " • "
            parts.joinToString(sep)
        }
    }

    fun displayTarget(): String = when (outboundType) {
        TARGET_DEFAULT_PROXY -> app.getString(R.string.diversion_target_default)
        TARGET_DIRECT -> app.getString(R.string.route_bypass)
        TARGET_BLOCK -> app.getString(R.string.route_block)
        TARGET_PROXY -> {
            val proxy = ProfileManager.getProfile(targetId)
            proxy?.displayName() ?: targetNameHint.takeIf { it.isNotBlank() }
            ?: app.getString(R.string.diversion_target_missing)
        }

        TARGET_PROVIDER -> {
            val group = SagerDatabase.groupDao.getById(targetId)
            val groupName = group?.displayName() ?: app.getString(R.string.diversion_target_missing)
            val modeLabel = ProxyStrategyGroup.strategyTypeLabel(providerMode)
            "$groupName ($modeLabel)"
        }

        TARGET_STRATEGY_GROUP -> {
            val sg = SagerDatabase.strategyGroupDao.getById(targetId)
            if (sg == null) {
                app.getString(R.string.diversion_target_missing)
            } else {
                val modeLabel = ProxyStrategyGroup.strategyTypeLabel(sg.strategyType)
                if (sg.isPureMultiNodeGroup()) {
                    val count = sg.extraProxyIdList().size
                    val pinned = if (sg.strategyType == ProxyStrategyGroup.TYPE_SELECTOR && sg.selectedProxyName.isNotBlank()) {
                        " · ${sg.selectedProxyName}"
                    } else ""
                    app.getString(R.string.diversion_multi_node_target_summary, count, modeLabel) + pinned
                } else {
                    "${sg.displayName()} ($modeLabel)"
                }
            }
        }

        else -> app.getString(R.string.diversion_target_default)
    }

    fun runtimeGroupTag(): String? = when (outboundType) {
        TARGET_PROVIDER -> ProxyStrategyGroup.providerOutboundTag(targetId, providerMode)
        TARGET_STRATEGY_GROUP -> "sg-$targetId"
        else -> null
    }

    @androidx.room.Dao
    interface Dao {
        @Query("SELECT * FROM diversion_rules ORDER BY userOrder")
        fun allRules(): List<DiversionRule>

        @Query("SELECT * FROM diversion_rules WHERE enabled = :enabled ORDER BY userOrder")
        fun enabledRules(enabled: Boolean = true): List<DiversionRule>

        @Query("SELECT MAX(userOrder) + 1 FROM diversion_rules")
        fun nextOrder(): Long?

        @Query("SELECT * FROM diversion_rules WHERE id = :id")
        fun getById(id: Long): DiversionRule?

        @Query("DELETE FROM diversion_rules WHERE id = :id")
        fun deleteById(id: Long): Int

        @Delete
        fun deleteRule(rule: DiversionRule)

        @Delete
        fun deleteRules(rules: List<DiversionRule>)

        @Insert
        fun createRule(rule: DiversionRule): Long

        @Update
        fun updateRule(rule: DiversionRule)

        @Update
        fun updateRules(rules: List<DiversionRule>)

        @Query("DELETE FROM diversion_rules")
        fun reset()

        @Insert
        fun insert(rules: List<DiversionRule>)
    }
}
