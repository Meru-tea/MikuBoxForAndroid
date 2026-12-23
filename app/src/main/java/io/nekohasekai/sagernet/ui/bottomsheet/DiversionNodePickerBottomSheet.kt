package io.nekohasekai.sagernet.ui.bottomsheet

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyStrategyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutDiversionNodePickerItemBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionNodePickerSheetBinding
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DiversionNodePickerBottomSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "DiversionNodePickerBottomSheet"
        const val REQUEST_KEY = "diversion_node_picker_result"
        const val RESULT_PROXY_IDS = "selected_proxy_ids"
        private const val ARG_INITIAL_IDS = "initial_proxy_ids"
        private const val PROVIDER_ALL = -1L

        fun newInstance(initialSelectedIds: Collection<Long>): DiversionNodePickerBottomSheet =
            DiversionNodePickerBottomSheet().apply {
                arguments = Bundle().apply {
                    putLongArray(ARG_INITIAL_IDS, initialSelectedIds.distinct().toLongArray())
                }
            }
    }

    private data class NodeItem(
        val proxy: ProxyEntity,
        val providerName: String,
        val protocolLabel: String,
        val displayName: String,
    )

    private var _binding: LayoutDiversionNodePickerSheetBinding? = null
    private val binding get() = _binding!!

    private var allItems: List<NodeItem> = emptyList()
    private var visibleItems: List<NodeItem> = emptyList()
    private var providerList: List<Pair<Long, String>> = emptyList()
    private var providerCounts: Map<Long, Int> = emptyMap()
    private var proxyToProviderId: Map<Long, Long> = emptyMap()

    private val selectedIds = LinkedHashSet<Long>()
    private var activeProviderFilter: Long = PROVIDER_ALL
    private var activeRegionRegex: Regex? = null
    private var searchQuery: String = ""

    private lateinit var adapter: PickerAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.getLongArray(ARG_INITIAL_IDS)?.forEach { selectedIds.add(it) }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = LayoutDiversionNodePickerSheetBinding.inflate(inflater, container, false)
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
        adapter = PickerAdapter()
        binding.nodePickerList.layoutManager = LinearLayoutManager(requireContext())
        binding.nodePickerList.adapter = adapter

        binding.editNodeSearch.addTextChangedListener {
            searchQuery = it?.toString()?.trim().orEmpty()
            applyFilter()
        }

        binding.btnSelectVisible.setOnClickListener {
            visibleItems.forEach { selectedIds.add(it.proxy.id) }
            adapter.notifyDataSetChanged()
            refreshSummary()
        }

        binding.btnClearSelection.setOnClickListener {
            selectedIds.clear()
            adapter.notifyDataSetChanged()
            refreshSummary()
        }

        binding.btnConfirmNodes.setOnClickListener {
            setFragmentResult(
                REQUEST_KEY,
                bundleOf(RESULT_PROXY_IDS to selectedIds.toLongArray())
            )
            dismissAllowingStateLoss()
        }

        loadNodes()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun loadNodes() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val groups = SagerDatabase.groupDao.allGroups()
                val groupNames = groups.associate { it.id to it.displayName() }
                val items = mutableListOf<NodeItem>()
                val counts = LinkedHashMap<Long, Int>()
                val providers = mutableListOf<Pair<Long, String>>()
                val pToG = HashMap<Long, Long>()

                for (g in groups) {
                    val proxies = ProxyStrategyGroup.filterProxies(
                        SagerDatabase.proxyDao.getByGroup(g.id), "", ""
                    )
                    if (proxies.isEmpty()) continue
                    val gName = groupNames[g.id].orEmpty()
                    providers.add(g.id to gName)
                    counts[g.id] = proxies.size
                    for (p in proxies) {
                        pToG[p.id] = g.id
                        items.add(
                            NodeItem(
                                proxy = p,
                                providerName = gName,
                                protocolLabel = p.displayType(),
                                displayName = p.displayName(),
                            )
                        )
                    }
                }
                Triple(items, providers to counts, pToG)
            }

            if (_binding == null) return@launch
            allItems = loaded.first
            providerList = loaded.second.first
            providerCounts = loaded.second.second
            proxyToProviderId = loaded.third

            // Drop any stale IDs that no longer exist in DB
            selectedIds.retainAll(proxyToProviderId.keys)

            renderProviderFilterChips()
            renderRegionFilterChips()
            applyFilter()
            refreshSummary()
        }
    }

    private fun renderProviderFilterChips() {
        binding.providerFilterChips.removeAllViews()
        val ctx = requireContext()

        fun addChip(id: Long, label: String, checked: Boolean) {
            val chip = Chip(ctx).apply {
                text = label
                isCheckable = true
                isChecked = checked
                chipBackgroundColor = androidx.core.content.ContextCompat.getColorStateList(ctx, R.color.diversion_chip_bg)
                setTextColor(androidx.core.content.ContextCompat.getColorStateList(ctx, R.color.diversion_chip_text))
                chipStrokeColor = androidx.core.content.ContextCompat.getColorStateList(ctx, R.color.diversion_chip_stroke)
                chipStrokeWidth = resources.displayMetrics.density
                setOnClickListener {
                    activeProviderFilter = id
                    applyFilter()
                }
            }
            binding.providerFilterChips.addView(chip)
        }

        addChip(
            PROVIDER_ALL,
            "${getString(R.string.diversion_node_picker_all_providers)} (${allItems.size})",
            activeProviderFilter == PROVIDER_ALL
        )
        for ((gid, name) in providerList) {
            val count = providerCounts[gid] ?: 0
            addChip(gid, "$name ($count)", activeProviderFilter == gid)
        }
    }

    private fun renderRegionFilterChips() {
        binding.regionFilterChips.removeAllViews()
        val ctx = requireContext()
        val regions = listOf(
            getString(R.string.diversion_region_all) to null,
            "HK / 香港" to Regex("香港|HK|Hong\\s*Kong|🇭🇰", RegexOption.IGNORE_CASE),
            "JP / 日本" to Regex("日本|JP|Japan|Tokyo|Osaka|🇯🇵", RegexOption.IGNORE_CASE),
            "US / 美国" to Regex("美国|美|US|USA|United\\s*States|🇺🇸", RegexOption.IGNORE_CASE),
            "SG / 新加坡" to Regex("新加坡|狮城|SG|Singapore|🇸🇬", RegexOption.IGNORE_CASE),
            "TW / 台湾" to Regex("台湾|台|TW|Taiwan|🇹🇼", RegexOption.IGNORE_CASE),
            "KR / 韩国" to Regex("韩国|韩|KR|Korea|Seoul|🇰🇷", RegexOption.IGNORE_CASE),
            "EU / 欧洲" to Regex("英国|德国|法国|荷兰|欧洲|UK|DE|FR|NL|GB|Europe|🇬🇧|🇩🇪|🇫🇷|🇳🇱", RegexOption.IGNORE_CASE),
        )
        for ((index, pair) in regions.withIndex()) {
            val (label, regex) = pair
            val chip = Chip(ctx).apply {
                text = label
                isCheckable = true
                isChecked = index == 0
                chipBackgroundColor = androidx.core.content.ContextCompat.getColorStateList(ctx, R.color.diversion_chip_bg)
                setTextColor(androidx.core.content.ContextCompat.getColorStateList(ctx, R.color.diversion_chip_text))
                chipStrokeColor = androidx.core.content.ContextCompat.getColorStateList(ctx, R.color.diversion_chip_stroke)
                chipStrokeWidth = resources.displayMetrics.density
                setOnClickListener {
                    activeRegionRegex = regex
                    applyFilter()
                }
            }
            binding.regionFilterChips.addView(chip)
        }
    }

    private fun applyFilter() {
        val q = searchQuery.lowercase()
        val reg = activeRegionRegex
        visibleItems = allItems.filter { item ->
            val matchProvider = activeProviderFilter == PROVIDER_ALL ||
                item.proxy.groupId == activeProviderFilter
            if (!matchProvider) return@filter false
            if (reg != null && !reg.containsMatchIn(item.displayName)) return@filter false
            if (q.isEmpty()) return@filter true
            item.displayName.lowercase().contains(q) ||
                item.providerName.lowercase().contains(q) ||
                item.protocolLabel.lowercase().contains(q)
        }
        binding.pickerEmptyView.isVisible = visibleItems.isEmpty()
        binding.nodePickerList.isVisible = visibleItems.isNotEmpty()
        adapter.notifyDataSetChanged()
    }

    private fun refreshSummary() {
        val providerHitCount = selectedIds.mapNotNull { proxyToProviderId[it] }.distinct().size
        binding.pickerSummary.text = getString(
            R.string.diversion_node_picker_summary,
            selectedIds.size,
            providerHitCount
        )
        binding.btnConfirmNodes.text = getString(
            R.string.diversion_node_picker_confirm,
            selectedIds.size
        )
    }

    private inner class PickerAdapter : RecyclerView.Adapter<PickerAdapter.VH>() {

        inner class VH(val itemBinding: LayoutDiversionNodePickerItemBinding) :
            RecyclerView.ViewHolder(itemBinding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ib = LayoutDiversionNodePickerItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return VH(ib)
        }

        override fun getItemCount(): Int = visibleItems.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = visibleItems[position]
            val ib = holder.itemBinding
            val checked = item.proxy.id in selectedIds
            ib.nodeCheckbox.isChecked = checked
            ib.nodeName.text = item.displayName
            ib.nodeSubtitle.text = if (item.providerName.isNotBlank()) {
                "${item.providerName} · ${item.protocolLabel}"
            } else {
                item.protocolLabel
            }

            val ping = item.proxy.ping
            if (ping > 0) {
                ib.nodeDelay.isVisible = true
                ib.nodeDelay.text = "${ping}ms"
                ib.nodeDelay.setTextColor(DiversionHotSwitchBottomSheet.delayColor(ping))
            } else {
                ib.nodeDelay.isVisible = false
            }

            ib.root.setOnClickListener {
                if (item.proxy.id in selectedIds) {
                    selectedIds.remove(item.proxy.id)
                } else {
                    selectedIds.add(item.proxy.id)
                }
                ib.nodeCheckbox.isChecked = item.proxy.id in selectedIds
                refreshSummary()
            }
        }
    }
}
