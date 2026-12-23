package io.nekohasekai.sagernet.ui.bottomsheet

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.utils.showBlur
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.database.DiversionRule
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyStrategyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutDiversionHotswitchItemBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionHotswitchSheetBinding
import io.nekohasekai.sagernet.ktx.needReload
import io.nekohasekai.sagernet.utils.DiversionClashApi
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DiversionHotSwitchBottomSheet : BottomSheetDialogFragment() {

    interface Callback {
        fun onHotSwitchCompleted(needVpnReload: Boolean)
    }

    companion object {
        const val TAG = "DiversionHotSwitchBottomSheet"
        private const val ARG_MODE = "mode"
        private const val ARG_TARGET_ID = "target_id"
        private const val ARG_PROVIDER_MODE = "provider_mode"

        private const val MODE_RULE = 0
        private const val MODE_STRATEGY = 1
        private const val MODE_PROVIDER = 2

        fun forRule(ruleId: Long) = DiversionHotSwitchBottomSheet().apply {
            arguments = Bundle().apply {
                putInt(ARG_MODE, MODE_RULE)
                putLong(ARG_TARGET_ID, ruleId)
            }
        }

        fun forStrategyGroup(strategyGroupId: Long) = DiversionHotSwitchBottomSheet().apply {
            arguments = Bundle().apply {
                putInt(ARG_MODE, MODE_STRATEGY)
                putLong(ARG_TARGET_ID, strategyGroupId)
            }
        }

        fun forProvider(providerGroupId: Long, providerMode: Int = ProxyStrategyGroup.TYPE_SELECTOR) =
            DiversionHotSwitchBottomSheet().apply {
                arguments = Bundle().apply {
                    putInt(ARG_MODE, MODE_PROVIDER)
                    putLong(ARG_TARGET_ID, providerGroupId)
                    putInt(ARG_PROVIDER_MODE, providerMode)
                }
            }

        fun delayColor(delayMs: Int): Int = when {
            delayMs <= 0 -> Color.parseColor("#E53935")
            delayMs < 150 -> Color.parseColor("#2E7D32")
            delayMs < 400 -> Color.parseColor("#EF6C00")
            else -> Color.parseColor("#E53935")
        }
    }

    private var _binding: LayoutDiversionHotswitchSheetBinding? = null
    private val binding get() = _binding!!

    private data class SwitchRow(
        val id: String,
        val title: String,
        val subtitle: String,
        val runtimeTag: String?,
        val proxyEntity: ProxyEntity? = null,
        val isAutoEntry: Boolean = false,
        val isSelected: Boolean = false,
        val delayMs: Int = -1,
        val onClickAction: (() -> Unit)? = null,
    )

    private var rows = mutableListOf<SwitchRow>()
    private lateinit var adapter: NodeAdapter
    private var liveGroupTag: String? = null
    private var liveSnapshot: DiversionClashApi.RuntimeSnapshot? = null
    private var currentTestUrl: String = DataStore.connectionTestURL

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = LayoutDiversionHotswitchSheetBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        val sheetDialog = dialog as? BottomSheetDialog
        Theme.applyWindowBlur(sheetDialog?.window)
        sheetDialog?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = NodeAdapter()
        binding.hotswitchList.layoutManager = LinearLayoutManager(requireContext())
        binding.hotswitchList.adapter = adapter

        binding.btnSheetTest.setOnClickListener {
            runGroupLatencyTest()
        }

        binding.btnSheetExitIp.setOnClickListener {
            binding.btnSheetExitIp.isEnabled = false
            Toast.makeText(requireContext(), R.string.diversion_exit_ip_checking, Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val info = DiversionClashApi.probeExitIp()
                if (_binding == null || !isAdded) return@launch
                binding.btnSheetExitIp.isEnabled = true
                if (info != null) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.diversion_exit_ip_title)
                        .setMessage(info.formatted())
                        .setPositiveButton(android.R.string.ok, null)
                        .showBlur()
                } else {
                    Toast.makeText(requireContext(), R.string.diversion_exit_ip_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }

        loadData()
    }

    private fun notifyCallback(needVpnReload: Boolean) {
        (parentFragment as? Callback)?.onHotSwitchCompleted(needVpnReload)
        (activity as? Callback)?.onHotSwitchCompleted(needVpnReload)
    }

    private fun loadData() {
        val args = requireArguments()
        val mode = args.getInt(ARG_MODE, MODE_RULE)
        val targetId = args.getLong(ARG_TARGET_ID, 0L)
        val provModeArg = args.getInt(ARG_PROVIDER_MODE, ProxyStrategyGroup.TYPE_SELECTOR)

        lifecycleScope.launch {
            val snapshot = if (DiversionClashApi.isAvailable()) {
                DiversionClashApi.fetchSnapshot()
            } else {
                null
            }
            liveSnapshot = snapshot

            val built = withContext(Dispatchers.IO) {
                val groupNameMap = SagerDatabase.groupDao.allGroups().associate { it.id to it.displayName() }
                when (mode) {
                    MODE_RULE -> buildForRule(targetId, snapshot, groupNameMap)
                    MODE_STRATEGY -> buildForStrategy(targetId, snapshot, groupNameMap)
                    MODE_PROVIDER -> buildForProvider(targetId, provModeArg, snapshot, groupNameMap)
                    else -> Triple("", "", emptyList())
                }
            }

            if (_binding == null) return@launch
            binding.sheetTitle.text = built.first
            binding.sheetSubtitle.text = built.second
            binding.btnSheetTest.isVisible = liveGroupTag != null && snapshot?.proxies?.containsKey(liveGroupTag) == true

            rows.clear()
            rows.addAll(built.third)
            adapter.notifyDataSetChanged()
        }
    }

    private fun buildForRule(
        ruleId: Long,
        snapshot: DiversionClashApi.RuntimeSnapshot?,
        groupNameMap: Map<Long, String>,
    ): Triple<String, String, List<SwitchRow>> {
        val rule = SagerDatabase.diversionRuleDao.getById(ruleId)
            ?: return Triple(getString(R.string.diversion_hotswitch_title), "", emptyList())

        // Setup quick target switch chips on main thread via post
        view?.post {
            if (_binding != null) setupRuleQuickChips(rule)
        }

        return when (rule.outboundType) {
            DiversionRule.TARGET_STRATEGY_GROUP -> {
                val res = buildForStrategy(rule.targetId, snapshot, groupNameMap)
                Triple("${rule.displayName()} · ${res.first}", res.second, res.third)
            }

            DiversionRule.TARGET_PROVIDER -> {
                val res = buildForProvider(rule.targetId, rule.providerMode, snapshot, groupNameMap)
                Triple("${rule.displayName()} · ${res.first}", res.second, res.third)
            }

            else -> {
                liveGroupTag = null
                val list = mutableListOf<SwitchRow>()
                val groups = SagerDatabase.groupDao.allGroups()
                val strategyGroups = SagerDatabase.strategyGroupDao.allGroups()

                // Offer all strategy groups as quick switches
                for (sg in strategyGroups) {
                    val candidates = sg.resolveCandidateProxies()
                    if (candidates.isEmpty()) continue
                    list.add(
                        SwitchRow(
                            id = "pick-sg-${sg.id}",
                            title = sg.displayName(),
                            subtitle = getString(
                                R.string.diversion_strategy_summary,
                                candidates.size,
                                ProxyStrategyGroup.strategyTypeLabel(sg.strategyType)
                            ),
                            runtimeTag = null,
                            isSelected = false,
                            onClickAction = {
                                applyRuleTargetChange(
                                    rule,
                                    DiversionRule.TARGET_STRATEGY_GROUP,
                                    sg.id,
                                    sg.strategyType,
                                )
                            }
                        )
                    )
                }

                // Offer all non-empty providers as quick switches (default URLTest)
                for (g in groups) {
                    val proxies = ProxyStrategyGroup.filterProxies(SagerDatabase.proxyDao.getByGroup(g.id), "", "")
                    if (proxies.isEmpty()) continue
                    list.add(
                        SwitchRow(
                            id = "pick-pv-${g.id}",
                            title = g.displayName(),
                            subtitle = "${getString(R.string.diversion_target_provider)} · ${proxies.size}",
                            runtimeTag = null,
                            isSelected = false,
                            onClickAction = {
                                applyRuleTargetChange(
                                    rule,
                                    DiversionRule.TARGET_PROVIDER,
                                    g.id,
                                    ProxyStrategyGroup.TYPE_URLTEST,
                                )
                            }
                        )
                    )
                }

                val sub = getString(R.string.diversion_hotswitch_quick_actions) + ": " + rule.displayTarget()
                Triple(rule.displayName(), sub, list)
            }
        }
    }

    private fun setupRuleQuickChips(rule: DiversionRule) {
        binding.quickTargetRow.isVisible = true
        binding.quickTargetChips.removeAllViews()

        fun addChip(label: String, selected: Boolean, onClick: () -> Unit) {
            val chip = Chip(requireContext()).apply {
                text = label
                isCheckable = true
                isChecked = selected
                setOnClickListener { onClick() }
            }
            binding.quickTargetChips.addView(chip)
        }

        addChip(
            getString(R.string.diversion_target_default),
            rule.outboundType == DiversionRule.TARGET_DEFAULT_PROXY
        ) {
            applyRuleTargetChange(rule, DiversionRule.TARGET_DEFAULT_PROXY, 0L, rule.providerMode)
        }
        addChip(
            getString(R.string.route_bypass),
            rule.outboundType == DiversionRule.TARGET_DIRECT
        ) {
            applyRuleTargetChange(rule, DiversionRule.TARGET_DIRECT, 0L, rule.providerMode)
        }
        addChip(
            getString(R.string.route_block),
            rule.outboundType == DiversionRule.TARGET_BLOCK
        ) {
            applyRuleTargetChange(rule, DiversionRule.TARGET_BLOCK, 0L, rule.providerMode)
        }
    }

    private fun applyRuleTargetChange(
        rule: DiversionRule,
        newType: Int,
        newTargetId: Long,
        newProvMode: Int,
    ) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                rule.outboundType = newType
                rule.targetId = newTargetId
                rule.providerMode = newProvMode
                DiversionManager.updateRule(rule)
            }
            if (DataStore.serviceState.connected) {
                needReload()
            }
            notifyCallback(true)
            dismissAllowingStateLoss()
        }
    }

    private fun buildForStrategy(
        sgId: Long,
        snapshot: DiversionClashApi.RuntimeSnapshot?,
        groupNameMap: Map<Long, String>,
    ): Triple<String, String, List<SwitchRow>> {
        val sg = SagerDatabase.strategyGroupDao.getById(sgId)
            ?: return Triple(getString(R.string.diversion_target_missing), "", emptyList())
        val groupTag = sg.outboundTag()
        currentTestUrl = sg.effectiveTestUrl()
        val candidates = sg.resolveCandidateProxies()
        val runtimeState = snapshot?.proxies?.get(groupTag)
        val isLive = runtimeState != null
        liveGroupTag = if (isLive) groupTag else null

        val subtitle = if (isLive) {
            getString(R.string.diversion_hotswitch_live)
        } else {
            getString(R.string.diversion_hotswitch_offline)
        }

        val result = buildGroupMemberRows(
            groupTag = groupTag,
            strategyType = sg.strategyType,
            candidates = candidates,
            persistedSelected = sg.resolveSelectedProxy(candidates),
            snapshot = snapshot,
            groupNameMap = groupNameMap,
            persistOffline = { proxy ->
                sg.selectedProxyId = proxy.id
                sg.selectedProxyName = proxy.displayName()
                sg.selectedProxyUuid = proxy.uuid
                DiversionManager.updateStrategyGroup(sg)
            }
        )
        return Triple(sg.displayName(), subtitle, result)
    }

    private fun buildForProvider(
        providerGroupId: Long,
        providerMode: Int,
        snapshot: DiversionClashApi.RuntimeSnapshot?,
        groupNameMap: Map<Long, String>,
    ): Triple<String, String, List<SwitchRow>> {
        val group = SagerDatabase.groupDao.getById(providerGroupId)
            ?: return Triple(getString(R.string.diversion_target_missing), "", emptyList())
        currentTestUrl = DataStore.connectionTestURL

        // Prefer matching runtime tag if any mode of this provider is live in Clash API
        val preferredTag = ProxyStrategyGroup.providerOutboundTag(providerGroupId, providerMode)
        val activeTag = when {
            snapshot?.proxies?.containsKey(preferredTag) == true -> preferredTag
            snapshot?.proxies?.containsKey(ProxyStrategyGroup.providerOutboundTag(providerGroupId, ProxyStrategyGroup.TYPE_URLTEST)) == true ->
                ProxyStrategyGroup.providerOutboundTag(providerGroupId, ProxyStrategyGroup.TYPE_URLTEST)
            snapshot?.proxies?.containsKey(ProxyStrategyGroup.providerOutboundTag(providerGroupId, ProxyStrategyGroup.TYPE_SELECTOR)) == true ->
                ProxyStrategyGroup.providerOutboundTag(providerGroupId, ProxyStrategyGroup.TYPE_SELECTOR)
            snapshot?.proxies?.containsKey(ProxyStrategyGroup.providerOutboundTag(providerGroupId, ProxyStrategyGroup.TYPE_FAILOVER)) == true ->
                ProxyStrategyGroup.providerOutboundTag(providerGroupId, ProxyStrategyGroup.TYPE_FAILOVER)
            else -> preferredTag
        }
        val activeMode = activeTag.substringAfterLast("-").toIntOrNull() ?: providerMode
        val isLive = snapshot?.proxies?.containsKey(activeTag) == true
        liveGroupTag = if (isLive) activeTag else null

        val candidates = ProxyStrategyGroup.filterProxies(
            SagerDatabase.proxyDao.getByGroup(providerGroupId), "", ""
        )
        val subtitle = if (isLive) {
            getString(R.string.diversion_hotswitch_live)
        } else {
            getString(R.string.diversion_hotswitch_offline)
        }

        val result = buildGroupMemberRows(
            groupTag = activeTag,
            strategyType = activeMode,
            candidates = candidates,
            persistedSelected = DiversionManager.resolveProviderSelectedProxy(providerGroupId, candidates),
            snapshot = snapshot,
            groupNameMap = groupNameMap,
            persistOffline = { proxy ->
                DiversionManager.setProviderSelection(providerGroupId, proxy)
            }
        )
        return Triple(group.displayName(), subtitle, result)
    }

    private fun buildGroupMemberRows(
        groupTag: String,
        strategyType: Int,
        candidates: List<ProxyEntity>,
        persistedSelected: ProxyEntity?,
        snapshot: DiversionClashApi.RuntimeSnapshot?,
        groupNameMap: Map<Long, String>,
        persistOffline: (ProxyEntity) -> Unit,
    ): List<SwitchRow> {
        val list = mutableListOf<SwitchRow>()
        val runtimeState = snapshot?.proxies?.get(groupTag)
        val proxyIdToTag = HashMap<Long, String>()
        snapshot?.tagToProxyId?.forEach { (tag, pid) ->
            if (!proxyIdToTag.containsKey(pid)) proxyIdToTag[pid] = tag
        }

        // Top Auto option for URLTest / Failover
        val autoTag = "$groupTag-auto"
        val hasLiveAuto = runtimeState != null && autoTag in runtimeState.all
        if (hasLiveAuto) {
            val autoNow = snapshot?.resolveLeafTag(autoTag)
            val autoLabel = if (autoNow != null && autoNow != autoTag) {
                snapshot.resolveDisplayLabel(autoNow)
            } else {
                ""
            }
            val modeLabel = ProxyStrategyGroup.strategyTypeLabel(strategyType)
            val sub = if (autoLabel.isNotBlank()) {
                "$modeLabel → $autoLabel"
            } else {
                getString(R.string.diversion_hotswitch_auto_desc, modeLabel)
            }
            list.add(
                SwitchRow(
                    id = autoTag,
                    title = "${getString(R.string.diversion_auto_prefix)} ($modeLabel)",
                    subtitle = sub,
                    runtimeTag = autoTag,
                    isAutoEntry = true,
                    isSelected = runtimeState?.now == autoTag,
                    delayMs = snapshot?.resolveDelay(autoTag) ?: -1,
                    onClickAction = {
                        performLiveSwitch(groupTag, autoTag, getString(R.string.diversion_auto_prefix))
                    }
                )
            )
        }

        for (proxy in candidates) {
            val tag = proxyIdToTag[proxy.id]
            val isLiveMember = runtimeState != null && tag != null && tag in runtimeState.all
            val isSelected = if (runtimeState != null) {
                tag != null && runtimeState.now == tag
            } else {
                persistedSelected?.id == proxy.id
            }
            val delay = if (tag != null) snapshot?.resolveDelay(tag) ?: -1 else proxy.ping
            val providerName = groupNameMap[proxy.groupId] ?: ""
            val proto = proxy.displayType()
            val sub = if (providerName.isNotBlank()) "$providerName · $proto" else proto

            list.add(
                SwitchRow(
                    id = "p-${proxy.id}",
                    title = proxy.displayName(),
                    subtitle = sub,
                    runtimeTag = tag,
                    proxyEntity = proxy,
                    isSelected = isSelected,
                    delayMs = delay,
                    onClickAction = {
                        if (isLiveMember && tag != null) {
                            performLiveSwitch(groupTag, tag, proxy.displayName())
                        } else {
                            lifecycleScope.launch {
                                withContext(Dispatchers.IO) {
                                    persistOffline(proxy)
                                }
                                Toast.makeText(
                                    requireContext(),
                                    getString(R.string.diversion_hotswitch_switched, proxy.displayName()),
                                    Toast.LENGTH_SHORT
                                ).show()
                                val needReloadVpn = DataStore.serviceState.connected
                                if (needReloadVpn) needReload()
                                notifyCallback(needReloadVpn)
                                dismissAllowingStateLoss()
                            }
                        }
                    }
                )
            )
        }

        return list
    }

    private fun performLiveSwitch(groupTag: String, targetTag: String, displayLabel: String) {
        lifecycleScope.launch {
            val ok = DiversionClashApi.selectAndPersist(
                groupTag = groupTag,
                targetTag = targetTag,
                tagToProxyId = liveSnapshot?.tagToProxyId ?: DiversionClashApi.loadTagToProxyIdMap(),
            )
            if (_binding == null) return@launch
            if (ok) {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.diversion_hotswitch_switched, displayLabel),
                    Toast.LENGTH_SHORT
                ).show()
                notifyCallback(false)
                dismissAllowingStateLoss()
            } else {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.diversion_hotswitch_failed),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun runGroupLatencyTest() {
        val groupTag = liveGroupTag ?: return
        binding.btnSheetTest.isEnabled = false
        binding.btnSheetTest.text = getString(R.string.diversion_hotswitch_testing)
        lifecycleScope.launch {
            val memberTags = rows.mapNotNull { it.runtimeTag }
            val results = DiversionClashApi.testGroupDelay(groupTag, memberTags, currentTestUrl)
            val refreshed = DiversionClashApi.fetchSnapshot()
            if (_binding == null) return@launch
            liveSnapshot = refreshed ?: liveSnapshot
            binding.btnSheetTest.isEnabled = true
            binding.btnSheetTest.text = getString(R.string.diversion_action_test_all)

            for (i in rows.indices) {
                val r = rows[i]
                val t = r.runtimeTag ?: continue
                val d = results[t] ?: liveSnapshot?.resolveDelay(t) ?: -1
                rows[i] = r.copy(delayMs = d)
            }
            adapter.notifyDataSetChanged()
            notifyCallback(false)
        }
    }

    private inner class NodeAdapter : RecyclerView.Adapter<NodeAdapter.Holder>() {

        inner class Holder(val itemBinding: LayoutDiversionHotswitchItemBinding) :
            RecyclerView.ViewHolder(itemBinding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            return Holder(
                LayoutDiversionHotswitchItemBinding.inflate(layoutInflater, parent, false)
            )
        }

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = rows[position]
            val b = holder.itemBinding
            b.nodeName.text = item.title
            b.nodeSubtitle.text = item.subtitle
            b.nodeSelectedIcon.isVisible = item.isSelected

            val bgColor = if (item.isSelected) {
                MaterialColors.getColor(
                    b.nodeCard,
                    com.google.android.material.R.attr.colorPrimaryContainer,
                    Color.TRANSPARENT
                )
            } else {
                MaterialColors.getColor(b.nodeCard, R.attr.colorCard, Color.TRANSPARENT)
            }
            b.nodeCard.setCardBackgroundColor(ColorStateList.valueOf(bgColor))

            if (item.delayMs > 0) {
                b.nodeDelay.isVisible = true
                b.nodeDelay.text = "${item.delayMs} ms"
                b.nodeDelay.setTextColor(delayColor(item.delayMs))
            } else {
                b.nodeDelay.isVisible = false
            }

            b.nodeCard.setOnClickListener {
                item.onClickAction?.invoke()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
