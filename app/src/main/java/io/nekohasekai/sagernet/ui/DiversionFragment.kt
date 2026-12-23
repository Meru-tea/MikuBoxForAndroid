package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.database.DiversionRule
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.ProxyStrategyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutDiversionProviderItemBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionProvidersTabBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionRuleItemBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionRulesTabBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionSectionHeaderBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionStrategyItemBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.needReload
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ui.bottomsheet.DiversionHotSwitchBottomSheet
import io.nekohasekai.sagernet.utils.DiversionClashApi
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.utils.showBlur
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.StatsBar
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

class DiversionFragment : ToolbarFragment(R.layout.layout_diversion),
    DiversionManager.Listener,
    DiversionHotSwitchBottomSheet.Callback {

    internal var runtimeSnapshot: DiversionClashApi.RuntimeSnapshot? = null
        private set

    private lateinit var tabLayout: TabLayout
    private lateinit var viewPager: ViewPager2

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)

        val collapsingToolbar = view.findViewById<CollapsingToolbarLayout>(R.id.collapsing_toolbar)
        collapsingToolbar.title = getString(R.string.menu_diversion)

        toolbar.inflateMenu(R.menu.diversion_menu)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_diversion_refresh -> {
                    refreshRuntimeSnapshot()
                    true
                }
                R.id.action_diversion_quick_assign -> {
                    startActivity(Intent(requireContext(), DiversionQuickAssignActivity::class.java))
                    true
                }
                R.id.action_diversion_new_rule -> {
                    startActivity(Intent(requireContext(), DiversionRuleEditActivity::class.java))
                    true
                }
                R.id.action_diversion_new_strategy -> {
                    startActivity(Intent(requireContext(), StrategyGroupEditActivity::class.java))
                    true
                }
                R.id.action_diversion_presets -> {
                    showPresetsDialog()
                    true
                }
                else -> false
            }
        }

        tabLayout = view.findViewById(R.id.diversion_tabs)
        viewPager = view.findViewById(R.id.diversion_pager)
        viewPager.adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount(): Int = 2
            override fun createFragment(position: Int): Fragment {
                return if (position == 0) {
                    DiversionRulesTabFragment()
                } else {
                    DiversionProvidersTabFragment()
                }
            }
        }

        TabLayoutMediator(tabLayout, viewPager) { tab, position ->
            tab.text = if (position == 0) {
                getString(R.string.diversion_tab_rules)
            } else {
                getString(R.string.diversion_tab_providers)
            }
        }.attach()

        DiversionManager.addListener(this)
    }

    override fun onResume() {
        super.onResume()
        refreshRuntimeSnapshot()
        notifyChildTabsRefresh()
    }

    override fun onDestroyView() {
        DiversionManager.removeListener(this)
        super.onDestroyView()
    }

    override fun onDiversionDataChanged() {
        view?.post {
            notifyChildTabsRefresh()
        }
    }

    override fun onHotSwitchCompleted(needVpnReload: Boolean) {
        refreshRuntimeSnapshot()
        notifyChildTabsRefresh()
    }

    fun refreshRuntimeSnapshot() {
        viewLifecycleOwner.lifecycleScope.launch {
            runtimeSnapshot = if (DiversionClashApi.isAvailable()) {
                DiversionClashApi.fetchSnapshot()
            } else {
                null
            }
            notifyChildTabsRefresh()
        }
    }

    fun notifyChildTabsRefresh() {
        if (!isAdded) return
        childFragmentManager.fragments.forEach { f ->
            when (f) {
                is DiversionRulesTabFragment -> f.reloadData()
                is DiversionProvidersTabFragment -> f.reloadData()
            }
        }
    }

    fun showPresetsDialog() {
        val presets = DiversionManager.PRESETS
        val labels = presets.map {
            "${getString(it.titleRes)}\n${getString(it.descRes)}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.diversion_preset_dialog_title)
            .setItems(labels) { _, which ->
                val preset = presets[which]
                runOnDefaultDispatcher {
                    val created = DiversionManager.createRuleFromPreset(preset)
                    onMainDispatcher {
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.diversion_preset_added, created.displayName()),
                            Toast.LENGTH_SHORT
                        ).show()
                        if (DataStore.serviceState.connected) {
                            needReload()
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .showBlur()
    }

    fun attachStatsBarScrollBehavior(recyclerView: RecyclerView) {
        val bottomAppBar = activity?.findViewById<StatsBar>(R.id.stats) ?: return
        ViewCompat.setNestedScrollingEnabled(recyclerView, true)
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val isConnected = DataStore.serviceState == BaseService.State.Connected
                val showController = DataStore.showBottomBar
                if (isConnected && showController) {
                    if (dy > 6) bottomAppBar.performHide()
                    else if (dy < -6) bottomAppBar.performShow()
                } else {
                    bottomAppBar.performHide()
                }
            }
        })
    }
}

class DiversionRulesTabFragment : Fragment() {

    private var _binding: LayoutDiversionRulesTabBinding? = null
    private val binding get() = _binding!!

    private val parentDiversion: DiversionFragment?
        get() = parentFragment as? DiversionFragment

    private val iconCache = ConcurrentHashMap<String, Drawable>()
    private lateinit var adapter: RulesAdapter
    private lateinit var undoManager: UndoSnackbarManager<DiversionRule>

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = LayoutDiversionRulesTabBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.btnQuickAssign.setOnClickListener {
            startActivity(Intent(requireContext(), DiversionQuickAssignActivity::class.java))
        }
        binding.btnNewRule.setOnClickListener {
            startActivity(Intent(requireContext(), DiversionRuleEditActivity::class.java))
        }
        binding.btnPresets.setOnClickListener {
            parentDiversion?.showPresetsDialog()
        }

        adapter = RulesAdapter()
        binding.diversionRuleList.layoutManager = LinearLayoutManager(requireContext())
        binding.diversionRuleList.adapter = adapter
        parentDiversion?.attachStatsBarScrollBehavior(binding.diversionRuleList)

        (activity as? MainActivity)?.let { act ->
            undoManager = UndoSnackbarManager(act, adapter)
        }

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            ItemTouchHelper.START
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                adapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val idx = viewHolder.bindingAdapterPosition
                val removed = adapter.removeAt(idx) ?: return
                if (::undoManager.isInitialized) {
                    undoManager.remove(idx to removed)
                } else {
                    runOnDefaultDispatcher { DiversionManager.deleteRule(removed) }
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                adapter.commitMove()
            }
        }).attachToRecyclerView(binding.diversionRuleList)

        reloadData()
    }

    fun reloadData() {
        if (_binding == null || !isAdded) return
        viewLifecycleOwner.lifecycleScope.launch {
            val rules = withContext(Dispatchers.IO) {
                DiversionManager.getRules()
            }
            if (_binding == null) return@launch
            adapter.submit(rules)
            binding.emptyRulesCard.isVisible = rules.isEmpty()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private inner class RulesAdapter :
        RecyclerView.Adapter<RulesAdapter.RuleHolder>(),
        UndoSnackbarManager.Interface<DiversionRule> {

        private val items = ArrayList<DiversionRule>()
        private val dirtyOrder = HashSet<DiversionRule>()

        fun submit(list: List<DiversionRule>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        fun move(from: Int, to: Int) {
            if (from !in items.indices || to !in items.indices) return
            val first = items[from]
            var prevOrder = first.userOrder
            val (step, range) = if (from < to) 1 to (from until to) else -1 to (from downTo to + 1)
            for (i in range) {
                val next = items[i + step]
                val order = next.userOrder
                next.userOrder = prevOrder
                prevOrder = order
                items[i] = next
                dirtyOrder.add(next)
            }
            first.userOrder = prevOrder
            items[to] = first
            dirtyOrder.add(first)
            notifyItemMoved(from, to)
        }

        fun commitMove() {
            if (dirtyOrder.isEmpty()) return
            val toSave = dirtyOrder.toList()
            dirtyOrder.clear()
            runOnDefaultDispatcher {
                DiversionManager.updateRules(toSave)
                onMainDispatcher {
                    if (DataStore.serviceState.connected) needReload()
                }
            }
        }

        fun removeAt(index: Int): DiversionRule? {
            if (index !in items.indices) return null
            val item = items.removeAt(index)
            notifyItemRemoved(index)
            binding.emptyRulesCard.isVisible = items.isEmpty()
            return item
        }

        override fun undo(actions: List<Pair<Int, DiversionRule>>) {
            for ((idx, item) in actions) {
                val safeIdx = idx.coerceIn(0, items.size)
                items.add(safeIdx, item)
                notifyItemInserted(safeIdx)
            }
            binding.emptyRulesCard.isVisible = items.isEmpty()
        }

        override fun commit(actions: List<Pair<Int, DiversionRule>>) {
            val toDelete = actions.map { it.second }
            runOnDefaultDispatcher {
                DiversionManager.deleteRules(toDelete)
                onMainDispatcher {
                    if (DataStore.serviceState.connected) needReload()
                }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RuleHolder {
            return RuleHolder(
                LayoutDiversionRuleItemBinding.inflate(layoutInflater, parent, false)
            )
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: RuleHolder, position: Int) {
            holder.bind(items[position])
        }

        inner class RuleHolder(val b: LayoutDiversionRuleItemBinding) :
            RecyclerView.ViewHolder(b.root) {

            fun bind(rule: DiversionRule) {
                b.ruleName.text = rule.displayName()
                b.ruleSummary.text = rule.mkSummary()
                b.cardRoot.alpha = if (rule.enabled) 1.0f else 0.62f

                // Enable switch (detach listener first to avoid recycled view triggers)
                b.switchEnable.setOnCheckedChangeListener(null)
                b.switchEnable.isChecked = rule.enabled
                b.switchEnable.setOnCheckedChangeListener { _, isChecked ->
                    rule.enabled = isChecked
                    b.cardRoot.alpha = if (isChecked) 1.0f else 0.62f
                    runOnDefaultDispatcher {
                        DiversionManager.updateRule(rule)
                        onMainDispatcher {
                            if (DataStore.serviceState.connected) needReload()
                        }
                    }
                }

                b.btnEdit.setOnClickListener {
                    startActivity(
                        Intent(requireContext(), DiversionRuleEditActivity::class.java).apply {
                            putExtra(DiversionRuleEditActivity.EXTRA_RULE_ID, rule.id)
                        }
                    )
                }

                // App icon stack (up to 5 real app icons + overflow pill)
                val pkgs = rule.packages.toList()
                if (pkgs.isNotEmpty()) {
                    b.appIconsRow.isVisible = true
                    b.appIconsContainer.removeAllViews()
                    val showCount = minOf(pkgs.size, 5)
                    val iconSize = dp2px(26)
                    val iconMargin = dp2px(4)
                    val pm = requireContext().packageManager
                    for (i in 0 until showCount) {
                        val pkg = pkgs[i]
                        val iv = ImageView(requireContext()).apply {
                            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                                if (i > 0) marginStart = iconMargin
                            }
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        }
                        val cached = iconCache[pkg]
                        if (cached != null) {
                            iv.setImageDrawable(cached)
                        } else {
                            iv.setImageResource(R.drawable.ic_baseline_android_24)
                            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                                val drawable = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                                if (drawable != null) {
                                    iconCache[pkg] = drawable
                                    withContext(Dispatchers.Main) {
                                        if (iv.isAttachedToWindow) iv.setImageDrawable(drawable)
                                    }
                                }
                            }
                        }
                        b.appIconsContainer.addView(iv)
                    }
                    if (pkgs.size > showCount) {
                        b.appMoreBadge.isVisible = true
                        b.appMoreBadge.text = "+${pkgs.size - showCount}"
                    } else {
                        b.appMoreBadge.isVisible = false
                    }
                } else {
                    b.appIconsRow.isVisible = false
                }

                // Legacy Per-App VPN conflict warning badge
                val conflicts = DiversionManager.getLegacyVpnConflictPackages(rule)
                if (conflicts.isNotEmpty() && rule.enabled) {
                    b.conflictBadgeCard.isVisible = true
                    b.conflictBadgeText.text =
                        getString(R.string.diversion_conflict_vpn_badge, conflicts.size)
                    b.conflictBadgeCard.setOnClickListener {
                        val pm = requireContext().packageManager
                        val names = conflicts.joinToString("\n") { pkg ->
                            val label = runCatching {
                                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                            }.getOrDefault(pkg)
                            "• $label ($pkg)"
                        }
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.diversion_conflict_vpn_dialog_title)
                            .setMessage(getString(R.string.diversion_conflict_vpn_dialog_msg, names))
                            .setPositiveButton(android.R.string.ok, null)
                            .showBlur()
                    }
                } else {
                    b.conflictBadgeCard.isVisible = false
                }

                // Interactive Outbound Pill with live node & latency
                b.outboundTitle.text = rule.displayTarget()
                val snapshot = parentDiversion?.runtimeSnapshot
                val groupTag = rule.runtimeGroupTag()
                if (snapshot != null && groupTag != null && snapshot.proxies.containsKey(groupTag)) {
                    val nowTag = snapshot.proxies[groupTag]?.now
                    if (!nowTag.isNullOrBlank()) {
                        b.outboundLiveNode.isVisible = true
                        b.outboundLiveNode.text = snapshot.resolveDisplayLabel(nowTag, groupTag)
                        val delay = snapshot.resolveDelay(nowTag)
                        if (delay > 0) {
                            b.outboundDelay.isVisible = true
                            b.outboundDelay.text = "$delay ms"
                            b.outboundDelay.setTextColor(DiversionHotSwitchBottomSheet.delayColor(delay))
                        } else {
                            b.outboundDelay.isVisible = false
                        }
                    } else {
                        b.outboundLiveNode.isVisible = false
                        b.outboundDelay.isVisible = false
                    }
                } else {
                    b.outboundLiveNode.isVisible = false
                    b.outboundDelay.isVisible = false
                }

                b.outboundPill.setOnClickListener {
                    val fm = parentDiversion?.childFragmentManager ?: childFragmentManager
                    DiversionHotSwitchBottomSheet.forRule(rule.id)
                        .show(fm, DiversionHotSwitchBottomSheet.TAG)
                }
            }
        }
    }
}

class DiversionProvidersTabFragment : Fragment() {

    private var _binding: LayoutDiversionProvidersTabBinding? = null
    private val binding get() = _binding!!

    private val parentDiversion: DiversionFragment?
        get() = parentFragment as? DiversionFragment

    private sealed class ListItem {
        data class Header(val title: String) : ListItem()
        data class EmptyHint(val message: String) : ListItem()
        data class StrategyItem(
            val group: ProxyStrategyGroup,
            val candidateCount: Int,
            val filterDesc: String,
            val offlineSelectedName: String,
        ) : ListItem()

        data class ProviderItem(
            val group: ProxyGroup,
            val nodeCount: Int,
            val usageCount: Int,
            val offlineSelectedName: String,
        ) : ListItem()
    }

    private val listItems = ArrayList<ListItem>()
    private lateinit var adapter: ProvidersAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = LayoutDiversionProvidersTabBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.btnNewStrategy.setOnClickListener {
            startActivity(Intent(requireContext(), StrategyGroupEditActivity::class.java))
        }
        binding.btnTestAll.setOnClickListener {
            testAllLiveGroups()
        }

        adapter = ProvidersAdapter()
        binding.providersRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.providersRecycler.adapter = adapter
        parentDiversion?.attachStatsBarScrollBehavior(binding.providersRecycler)

        reloadData()
    }

    fun reloadData() {
        if (_binding == null || !isAdded) return
        viewLifecycleOwner.lifecycleScope.launch {
            val built = withContext(Dispatchers.IO) {
                val result = ArrayList<ListItem>()
                val strategies = DiversionManager.getStrategyGroups()
                val allGroups = SagerDatabase.groupDao.allGroups()
                val allRules = DiversionManager.getRules()
                val proxiesByGroup = HashMap<Long, List<io.nekohasekai.sagernet.database.ProxyEntity>>()
                allGroups.forEach { g ->
                    proxiesByGroup[g.id] = ProxyStrategyGroup.filterProxies(
                        SagerDatabase.proxyDao.getByGroup(g.id), "", ""
                    )
                }

                // Section 1: Custom Strategy Groups
                result.add(ListItem.Header(getString(R.string.diversion_section_strategy_groups)))
                if (strategies.isEmpty()) {
                    result.add(ListItem.EmptyHint(getString(R.string.diversion_empty_strategies)))
                } else {
                    for (sg in strategies) {
                        val cands = sg.resolveCandidateProxies(proxiesByGroup = proxiesByGroup)
                        val filterParts = mutableListOf<String>()
                        if (sg.includeFilter.isNotBlank()) filterParts.add("+${sg.includeFilter}")
                        if (sg.excludeFilter.isNotBlank()) filterParts.add("-${sg.excludeFilter}")
                        val filterDesc = if (filterParts.isNotEmpty()) {
                            filterParts.joinToString(" ")
                        } else {
                            "${sg.providerGroupIdList().size} ${getString(R.string.diversion_target_provider)}"
                        }
                        val selName = sg.resolveSelectedProxy(cands)?.displayName() ?: ""
                        result.add(ListItem.StrategyItem(sg, cands.size, filterDesc, selName))
                    }
                }

                // Section 2: Providers (Subscriptions & Local Groups)
                result.add(ListItem.Header(getString(R.string.diversion_section_providers)))
                val nonEmptyProviders = allGroups.filter { (proxiesByGroup[it.id]?.size ?: 0) > 0 }
                if (nonEmptyProviders.isEmpty()) {
                    result.add(ListItem.EmptyHint(getString(R.string.diversion_empty_providers)))
                } else {
                    for (g in nonEmptyProviders) {
                        val nodes = proxiesByGroup[g.id] ?: emptyList()
                        val directRuleCount = allRules.count {
                            it.outboundType == DiversionRule.TARGET_PROVIDER && it.targetId == g.id
                        }
                        val sgUsageCount = strategies.count { g.id in it.providerGroupIdList() }
                        val selName = DiversionManager.resolveProviderSelectedProxy(g.id, nodes)
                            ?.displayName() ?: ""
                        result.add(
                            ListItem.ProviderItem(
                                group = g,
                                nodeCount = nodes.size,
                                usageCount = directRuleCount + sgUsageCount,
                                offlineSelectedName = selName,
                            )
                        )
                    }
                }
                result
            }

            if (_binding == null) return@launch
            listItems.clear()
            listItems.addAll(built)
            adapter.notifyDataSetChanged()
        }
    }

    private fun testAllLiveGroups() {
        val snapshot = parentDiversion?.runtimeSnapshot
        if (snapshot == null || !DiversionClashApi.isAvailable()) {
            Toast.makeText(
                requireContext(),
                getString(R.string.not_connected),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        binding.btnTestAll.isEnabled = false
        binding.btnTestAll.text = getString(R.string.diversion_hotswitch_testing)
        viewLifecycleOwner.lifecycleScope.launch {
            val groupTags = snapshot.proxies.keys.filter {
                (it.startsWith("sg-") || it.startsWith("pv-")) && !it.endsWith("-auto")
            }
            for (tag in groupTags) {
                val members = snapshot.proxies[tag]?.all ?: emptyList()
                DiversionClashApi.testGroupDelay(tag, members)
            }
            if (_binding == null) return@launch
            binding.btnTestAll.isEnabled = true
            binding.btnTestAll.text = getString(R.string.diversion_action_test_all)
            parentDiversion?.refreshRuntimeSnapshot()
        }
    }

    private fun testSingleStrategyGroup(sg: ProxyStrategyGroup) {
        val snapshot = parentDiversion?.runtimeSnapshot
        val tag = sg.outboundTag()
        if (snapshot == null || !snapshot.proxies.containsKey(tag)) {
            Toast.makeText(
                requireContext(),
                getString(R.string.diversion_hotswitch_offline),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        Toast.makeText(
            requireContext(),
            getString(R.string.diversion_hotswitch_testing),
            Toast.LENGTH_SHORT
        ).show()
        viewLifecycleOwner.lifecycleScope.launch {
            val members = snapshot.proxies[tag]?.all ?: emptyList()
            DiversionClashApi.testGroupDelay(tag, members, sg.effectiveTestUrl())
            parentDiversion?.refreshRuntimeSnapshot()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private inner class ProvidersAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_HEADER = 0
        private val TYPE_EMPTY = 1
        private val TYPE_STRATEGY = 2
        private val TYPE_PROVIDER = 3

        override fun getItemViewType(position: Int): Int = when (listItems[position]) {
            is ListItem.Header -> TYPE_HEADER
            is ListItem.EmptyHint -> TYPE_EMPTY
            is ListItem.StrategyItem -> TYPE_STRATEGY
            is ListItem.ProviderItem -> TYPE_PROVIDER
        }

        override fun getItemCount(): Int = listItems.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                TYPE_HEADER -> HeaderHolder(
                    LayoutDiversionSectionHeaderBinding.inflate(layoutInflater, parent, false)
                )
                TYPE_EMPTY -> EmptyHolder(
                    LayoutDiversionSectionHeaderBinding.inflate(layoutInflater, parent, false)
                )
                TYPE_STRATEGY -> StrategyHolder(
                    LayoutDiversionStrategyItemBinding.inflate(layoutInflater, parent, false)
                )
                else -> ProviderHolder(
                    LayoutDiversionProviderItemBinding.inflate(layoutInflater, parent, false)
                )
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = listItems[position]) {
                is ListItem.Header -> (holder as HeaderHolder).b.sectionTitle.text = item.title
                is ListItem.EmptyHint -> {
                    val tv = (holder as EmptyHolder).b.sectionTitle
                    tv.text = item.message
                    tv.alpha = 0.72f
                }
                is ListItem.StrategyItem -> (holder as StrategyHolder).bind(item)
                is ListItem.ProviderItem -> (holder as ProviderHolder).bind(item)
            }
        }

        inner class HeaderHolder(val b: LayoutDiversionSectionHeaderBinding) :
            RecyclerView.ViewHolder(b.root)

        inner class EmptyHolder(val b: LayoutDiversionSectionHeaderBinding) :
            RecyclerView.ViewHolder(b.root)

        inner class StrategyHolder(val b: LayoutDiversionStrategyItemBinding) :
            RecyclerView.ViewHolder(b.root) {

            fun bind(item: ListItem.StrategyItem) {
                val sg = item.group
                b.strategyName.text = sg.displayName()
                b.strategyModeChip.text = ProxyStrategyGroup.strategyTypeLabel(sg.strategyType)
                b.strategySummary.text = getString(
                    R.string.diversion_strategy_summary,
                    item.candidateCount,
                    item.filterDesc
                )
                b.cardRoot.alpha = if (sg.enabled) 1.0f else 0.62f

                b.switchEnable.setOnCheckedChangeListener(null)
                b.switchEnable.isChecked = sg.enabled
                b.switchEnable.setOnCheckedChangeListener { _, isChecked ->
                    sg.enabled = isChecked
                    b.cardRoot.alpha = if (isChecked) 1.0f else 0.62f
                    runOnDefaultDispatcher {
                        DiversionManager.updateStrategyGroup(sg)
                        onMainDispatcher {
                            if (DataStore.serviceState.connected) needReload()
                        }
                    }
                }

                b.btnEdit.setOnClickListener {
                    startActivity(
                        Intent(requireContext(), StrategyGroupEditActivity::class.java).apply {
                            putExtra(StrategyGroupEditActivity.EXTRA_STRATEGY_ID, sg.id)
                        }
                    )
                }

                b.btnTest.setOnClickListener {
                    testSingleStrategyGroup(sg)
                }

                val snapshot = parentDiversion?.runtimeSnapshot
                val tag = sg.outboundTag()
                val liveState = snapshot?.proxies?.get(tag)
                if (liveState != null && !liveState.now.isNullOrBlank()) {
                    b.strategyActiveNode.text = snapshot.resolveDisplayLabel(liveState.now, tag)
                    val delay = snapshot.resolveDelay(liveState.now)
                    if (delay > 0) {
                        b.strategyDelay.isVisible = true
                        b.strategyDelay.text = "$delay ms"
                        b.strategyDelay.setTextColor(DiversionHotSwitchBottomSheet.delayColor(delay))
                    } else {
                        b.strategyDelay.isVisible = false
                    }
                } else {
                    b.strategyActiveNode.text = item.offlineSelectedName.ifBlank {
                        getString(R.string.diversion_hotswitch_offline)
                    }
                    b.strategyDelay.isVisible = false
                }

                b.cardRoot.setOnClickListener {
                    val fm = parentDiversion?.childFragmentManager ?: childFragmentManager
                    DiversionHotSwitchBottomSheet.forStrategyGroup(sg.id)
                        .show(fm, DiversionHotSwitchBottomSheet.TAG)
                }
            }
        }

        inner class ProviderHolder(val b: LayoutDiversionProviderItemBinding) :
            RecyclerView.ViewHolder(b.root) {

            fun bind(item: ListItem.ProviderItem) {
                val g = item.group
                b.providerName.text = g.displayName()
                b.providerSummary.text = getString(
                    R.string.diversion_provider_summary,
                    item.nodeCount,
                    item.usageCount
                )

                val snapshot = parentDiversion?.runtimeSnapshot
                val liveTag = listOf(
                    ProxyStrategyGroup.providerOutboundTag(g.id, ProxyStrategyGroup.TYPE_URLTEST),
                    ProxyStrategyGroup.providerOutboundTag(g.id, ProxyStrategyGroup.TYPE_SELECTOR),
                    ProxyStrategyGroup.providerOutboundTag(g.id, ProxyStrategyGroup.TYPE_FAILOVER),
                ).firstOrNull { snapshot?.proxies?.containsKey(it) == true }

                if (snapshot != null && liveTag != null) {
                    val nowTag = snapshot.proxies[liveTag]?.now
                    if (!nowTag.isNullOrBlank()) {
                        b.providerSelectedNode.text = snapshot.resolveDisplayLabel(nowTag, liveTag)
                        val delay = snapshot.resolveDelay(nowTag)
                        if (delay > 0) {
                            b.providerDelay.isVisible = true
                            b.providerDelay.text = "$delay ms"
                            b.providerDelay.setTextColor(DiversionHotSwitchBottomSheet.delayColor(delay))
                        } else {
                            b.providerDelay.isVisible = false
                        }
                    } else {
                        b.providerSelectedNode.text = item.offlineSelectedName
                        b.providerDelay.isVisible = false
                    }
                } else {
                    b.providerSelectedNode.text = item.offlineSelectedName
                    b.providerDelay.isVisible = false
                }

                b.btnProviderRouteApps.setOnClickListener {
                    startActivity(
                        Intent(requireContext(), DiversionQuickAssignActivity::class.java).apply {
                            putExtra(DiversionQuickAssignActivity.EXTRA_PREFILL_PROVIDER_ID, g.id)
                        }
                    )
                }

                b.btnProviderNodes.setOnClickListener {
                    val fm = parentDiversion?.childFragmentManager ?: childFragmentManager
                    DiversionHotSwitchBottomSheet.forProvider(g.id)
                        .show(fm, DiversionHotSwitchBottomSheet.TAG)
                }
            }
        }
    }
}
