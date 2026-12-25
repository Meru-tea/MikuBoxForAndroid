package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.ProxyStrategyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutStrategyGroupEditBinding
import io.nekohasekai.sagernet.ui.bottomsheet.DiversionNodePickerBottomSheet
import io.nekohasekai.sagernet.utils.showBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StrategyGroupEditActivity : ThemedActivity() {

    companion object {
        const val EXTRA_STRATEGY_ID = "strategy_group_id"
    }

    private lateinit var binding: LayoutStrategyGroupEditBinding

    private var editingGroup: ProxyStrategyGroup = ProxyStrategyGroup()
    private var isNew: Boolean = true
    private var selectedMode: Int = ProxyStrategyGroup.TYPE_URLTEST
    private val selectedProviderIds = LinkedHashSet<Long>()
    private val selectedExtraProxyIds = LinkedHashSet<Long>()
    private var selectedPinnedId: Long = 0L
    private var selectedPinnedName: String = ""
    private var selectedPinnedUuid: String = ""
    private var allProviders: List<ProxyGroup> = emptyList()
    private var proxiesByGroup: Map<Long, List<ProxyEntity>> = emptyMap()
    private var proxiesById: Map<Long, ProxyEntity> = emptyMap()
    private var currentCandidates: List<ProxyEntity> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutStrategyGroupEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        (0 until binding.root.childCount)
            .map { binding.root.getChildAt(it) }
            .firstOrNull { it is androidx.core.widget.NestedScrollView }
            ?.let { io.nekohasekai.sagernet.utils.AdaptiveLayout.applyReadableHorizontalPadding(it, maxWidthDp = 760) }

        val strategyId = intent.getLongExtra(EXTRA_STRATEGY_ID, 0L)
        isNew = strategyId <= 0L

        binding.toolbar.setNavigationIcon(R.drawable.ic_navigation_close)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.title = getString(
            if (isNew) R.string.diversion_new_strategy_title else R.string.diversion_edit_strategy_title
        )
        binding.toolbar.inflateMenu(R.menu.diversion_edit_menu)
        binding.toolbar.menu.findItem(R.id.action_diversion_delete)?.isVisible = !isNew
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_diversion_save -> {
                    saveStrategyGroup()
                    true
                }
                R.id.action_diversion_delete -> {
                    confirmDelete()
                    true
                }
                else -> false
            }
        }

        supportFragmentManager.setFragmentResultListener(
            DiversionNodePickerBottomSheet.REQUEST_KEY, this
        ) { _, bundle ->
            val picked = bundle.getLongArray(DiversionNodePickerBottomSheet.RESULT_PROXY_IDS)
                ?: return@setFragmentResultListener
            selectedExtraProxyIds.clear()
            picked.forEach { selectedExtraProxyIds.add(it) }
            updateExtraNodesButtons()
            updateLivePreview()
        }

        setupQuickRegionChips()
        setupListeners()
        loadInitialData(strategyId)
    }

    private fun setupQuickRegionChips() {
        val regions = listOf(
            "香港|HK",
            "日本|JP",
            "美国|US",
            "新加坡|SG",
            "台湾|TW",
            "韩国|KR",
        )
        for (pattern in regions) {
            val chip = Chip(this).apply {
                text = pattern
                setOnClickListener {
                    val cur = binding.editIncludeFilter.text?.toString()?.trim().orEmpty()
                    val next = if (cur.isEmpty()) pattern else "$cur|$pattern"
                    binding.editIncludeFilter.setText(next)
                    binding.editIncludeFilter.setSelection(next.length)
                }
            }
            binding.regionQuickChips.addView(chip)
        }
    }

    private fun setupListeners() {
        binding.strategyModeChips.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedMode = when (checkedIds.firstOrNull()) {
                R.id.chip_mode_selector -> ProxyStrategyGroup.TYPE_SELECTOR
                R.id.chip_mode_failover -> ProxyStrategyGroup.TYPE_FAILOVER
                else -> ProxyStrategyGroup.TYPE_URLTEST
            }
            updateModeParamVisibility()
        }

        binding.btnPickExtraNodes.setOnClickListener {
            DiversionNodePickerBottomSheet.newInstance(selectedExtraProxyIds)
                .show(supportFragmentManager, DiversionNodePickerBottomSheet.TAG)
        }

        binding.btnClearExtraNodes.setOnClickListener {
            selectedExtraProxyIds.clear()
            updateExtraNodesButtons()
            updateLivePreview()
        }

        binding.btnPickPinnedNode.setOnClickListener {
            showPinnedNodeDialog()
        }

        binding.editIncludeFilter.addTextChangedListener { updateLivePreview() }
        binding.editExcludeFilter.addTextChangedListener { updateLivePreview() }
    }

    private fun updateModeParamVisibility() {
        binding.urltestParamsContainer.isVisible = selectedMode != ProxyStrategyGroup.TYPE_SELECTOR
        binding.toleranceLayout.isVisible = selectedMode == ProxyStrategyGroup.TYPE_URLTEST
        updatePinnedNodeButton()
    }

    private fun updateExtraNodesButtons() {
        val count = selectedExtraProxyIds.size
        binding.btnPickExtraNodes.text = getString(R.string.diversion_strategy_extra_nodes_btn, count)
        binding.btnClearExtraNodes.isVisible = count > 0
    }

    private fun updatePinnedNodeButton() {
        binding.btnPickPinnedNode.isVisible =
            selectedMode == ProxyStrategyGroup.TYPE_SELECTOR && currentCandidates.isNotEmpty()
        if (!binding.btnPickPinnedNode.isVisible) return

        val resolved = currentCandidates.firstOrNull { selectedPinnedId > 0L && it.id == selectedPinnedId }
            ?: currentCandidates.firstOrNull { selectedPinnedUuid.isNotBlank() && it.uuid == selectedPinnedUuid }
            ?: currentCandidates.firstOrNull { selectedPinnedName.isNotBlank() && it.displayName() == selectedPinnedName }
        val label = resolved?.displayName() ?: getString(R.string.diversion_strategy_pinned_node_auto)
        binding.btnPickPinnedNode.text = getString(R.string.diversion_strategy_pinned_node_btn, label)
    }

    private fun showPinnedNodeDialog() {
        val candidates = currentCandidates
        if (candidates.isEmpty()) return
        val groupMap = allProviders.associate { it.id to it.displayName() }
        val labels = candidates.map { p ->
            val gName = groupMap[p.groupId].orEmpty()
            if (gName.isNotBlank()) "[$gName] ${p.displayName()}" else p.displayName()
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.diversion_mode_selector)
            .setItems(labels) { _, which ->
                val chosen = candidates[which]
                selectedPinnedId = chosen.id
                selectedPinnedName = chosen.displayName()
                selectedPinnedUuid = chosen.uuid
                updatePinnedNodeButton()
            }
            .showBlur()
    }

    private fun loadInitialData(strategyId: Long) {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val groups = SagerDatabase.groupDao.allGroups()
                val map = HashMap<Long, List<ProxyEntity>>()
                val idMap = HashMap<Long, ProxyEntity>()
                for (g in groups) {
                    val list = SagerDatabase.proxyDao.getByGroup(g.id)
                    map[g.id] = list
                    list.forEach { idMap[it.id] = it }
                }
                allProviders = groups.filter {
                    ProxyStrategyGroup.filterProxies(map[it.id].orEmpty(), "", "").isNotEmpty()
                }
                proxiesByGroup = map
                proxiesById = idMap
                if (strategyId > 0L) SagerDatabase.strategyGroupDao.getById(strategyId) else null
            }

            if (loaded != null) {
                editingGroup = loaded.copy()
                selectedMode = loaded.strategyType
                selectedProviderIds.clear()
                selectedProviderIds.addAll(loaded.providerGroupIdList())
                selectedExtraProxyIds.clear()
                selectedExtraProxyIds.addAll(loaded.extraProxyIdList().filter { it in proxiesById })
                selectedPinnedId = loaded.selectedProxyId
                selectedPinnedName = loaded.selectedProxyName
                selectedPinnedUuid = loaded.selectedProxyUuid
            } else {
                editingGroup = ProxyStrategyGroup(
                    enabled = true,
                    strategyType = ProxyStrategyGroup.TYPE_URLTEST,
                    interruptExistConnections = true,
                )
                selectedMode = ProxyStrategyGroup.TYPE_URLTEST
                selectedProviderIds.clear()
                allProviders.forEach { selectedProviderIds.add(it.id) }
                selectedExtraProxyIds.clear()
                selectedPinnedId = 0L
                selectedPinnedName = ""
                selectedPinnedUuid = ""
            }

            binding.editStrategyName.setText(editingGroup.name)
            binding.switchStrategyEnabled.isChecked = editingGroup.enabled
            binding.switchInterruptConn.isChecked = editingGroup.interruptExistConnections
            binding.editIncludeFilter.setText(editingGroup.includeFilter)
            binding.editExcludeFilter.setText(editingGroup.excludeFilter)
            binding.editInterval.setText(editingGroup.effectiveIntervalSec().toString())
            binding.editTolerance.setText(editingGroup.toleranceMs.coerceAtLeast(10).toString())
            binding.editTestUrl.setText(editingGroup.testUrl)

            val modeChipId = when (selectedMode) {
                ProxyStrategyGroup.TYPE_SELECTOR -> R.id.chip_mode_selector
                ProxyStrategyGroup.TYPE_FAILOVER -> R.id.chip_mode_failover
                else -> R.id.chip_mode_urltest
            }
            binding.strategyModeChips.check(modeChipId)
            updateModeParamVisibility()

            renderProviderChips()
            updateExtraNodesButtons()
            updateLivePreview()
        }
    }

    private fun renderProviderChips() {
        binding.providerPickerChips.removeAllViews()
        for (provider in allProviders) {
            val count = ProxyStrategyGroup.filterProxies(
                proxiesByGroup[provider.id].orEmpty(), "", ""
            ).size
            val chip = Chip(this).apply {
                text = "${provider.displayName()} ($count)"
                isCheckable = true
                isChecked = provider.id in selectedProviderIds
                setOnCheckedChangeListener { _, checked ->
                    if (checked) {
                        selectedProviderIds.add(provider.id)
                    } else {
                        selectedProviderIds.remove(provider.id)
                    }
                    updateLivePreview()
                }
            }
            binding.providerPickerChips.addView(chip)
        }
    }

    private fun updateLivePreview() {
        val inc = binding.editIncludeFilter.text?.toString().orEmpty()
        val exc = binding.editExcludeFilter.text?.toString().orEmpty()

        val temp = ProxyStrategyGroup(
            providerGroupIds = selectedProviderIds.joinToString(","),
            extraProxyIds = selectedExtraProxyIds.joinToString(","),
            includeFilter = inc,
            excludeFilter = exc,
        )
        val matched = temp.resolveCandidateProxies(
            proxiesByGroup = proxiesByGroup,
            proxiesById = proxiesById,
        )
        currentCandidates = matched
        val providerHitCount = matched.map { it.groupId }.distinct().size

        if (matched.isEmpty()) {
            binding.filterPreviewCount.text = getString(R.string.diversion_filter_preview_empty)
            binding.filterPreviewSamples.isVisible = false
        } else {
            binding.filterPreviewCount.text = getString(
                R.string.diversion_filter_preview_count,
                matched.size,
                providerHitCount
            )
            val samples = matched.take(6).joinToString(" · ") { it.displayName() }
            binding.filterPreviewSamples.text = if (matched.size > 6) "$samples …" else samples
            binding.filterPreviewSamples.isVisible = true
        }
        updatePinnedNodeButton()
    }

    private fun saveStrategyGroup() {
        val name = binding.editStrategyName.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) {
            Toast.makeText(this, R.string.diversion_error_empty_name, Toast.LENGTH_SHORT).show()
            return
        }
        if (selectedProviderIds.isEmpty() && selectedExtraProxyIds.isEmpty()) {
            Toast.makeText(this, R.string.diversion_error_no_providers_or_nodes, Toast.LENGTH_SHORT).show()
            return
        }

        val interval = binding.editInterval.text?.toString()?.toIntOrNull()
            ?.coerceAtLeast(30) ?: ProxyStrategyGroup.DEFAULT_INTERVAL_SEC
        val tolerance = binding.editTolerance.text?.toString()?.toIntOrNull()
            ?.coerceAtLeast(10) ?: ProxyStrategyGroup.DEFAULT_TOLERANCE_MS

        val pinned = currentCandidates.firstOrNull { selectedPinnedId > 0L && it.id == selectedPinnedId }
            ?: currentCandidates.firstOrNull { selectedPinnedUuid.isNotBlank() && it.uuid == selectedPinnedUuid }
            ?: currentCandidates.firstOrNull { selectedPinnedName.isNotBlank() && it.displayName() == selectedPinnedName }

        val updated = editingGroup.copy(
            name = name,
            enabled = binding.switchStrategyEnabled.isChecked,
            strategyType = selectedMode,
            providerGroupIds = selectedProviderIds.joinToString(","),
            extraProxyIds = selectedExtraProxyIds.joinToString(","),
            includeFilter = binding.editIncludeFilter.text?.toString()?.trim().orEmpty(),
            excludeFilter = binding.editExcludeFilter.text?.toString()?.trim().orEmpty(),
            selectedProxyId = pinned?.id ?: 0L,
            selectedProxyName = pinned?.displayName().orEmpty(),
            selectedProxyUuid = pinned?.uuid.orEmpty(),
            interruptExistConnections = binding.switchInterruptConn.isChecked,
            intervalSec = interval,
            toleranceMs = tolerance,
            testUrl = binding.editTestUrl.text?.toString()?.trim().orEmpty(),
        )

        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                if (updated.id <= 0L) {
                    DiversionManager.createStrategyGroup(updated)
                } else {
                    DiversionManager.updateStrategyGroup(updated)
                }
            }
            if (DataStore.serviceState.connected) {
                Toast.makeText(
                    this@StrategyGroupEditActivity,
                    R.string.diversion_need_reload_hint,
                    Toast.LENGTH_SHORT
                ).show()
            }
            setResult(Activity.RESULT_OK)
            finish()
        }
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.confirm)
            .setMessage(R.string.delete_confirm_prompt)
            .setPositiveButton(R.string.yes) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        DiversionManager.deleteStrategyGroup(editingGroup)
                    }
                    if (DataStore.serviceState.connected) {
                        Toast.makeText(
                            this@StrategyGroupEditActivity,
                            R.string.diversion_need_reload_hint,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    finish()
                }
            }
            .setNegativeButton(R.string.no, null)
            .showBlur()
    }
}
