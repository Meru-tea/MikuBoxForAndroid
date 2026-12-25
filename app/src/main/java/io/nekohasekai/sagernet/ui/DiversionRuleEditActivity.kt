package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.database.DiversionRule
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyStrategyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutDiversionRuleEditBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.needReload
import io.nekohasekai.sagernet.ui.bottomsheet.DiversionNodePickerBottomSheet
import io.nekohasekai.sagernet.utils.showBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DiversionRuleEditActivity : ThemedActivity() {

    companion object {
        const val EXTRA_RULE_ID = "diversion_rule_id"
        const val EXTRA_PREFILL_PACKAGES = "diversion_prefill_packages"
        const val EXTRA_PREFILL_PROVIDER_ID = "diversion_prefill_provider_id"
    }

    private lateinit var binding: LayoutDiversionRuleEditBinding

    private var editingRule: DiversionRule = DiversionRule()
    private var isNew: Boolean = true
    private var selectedPackages = LinkedHashSet<String>()
    private var selectedOutboundType: Int = DiversionRule.TARGET_PROVIDER
    private var selectedTargetId: Long = 0L
    private var selectedProviderMode: Int = ProxyStrategyGroup.TYPE_URLTEST
    private var selectedTargetNameHint: String = ""
    private var selectedTargetUuidHint: String = ""

    // Direct cross-provider multi-node mode (backed by a pure multi-node ProxyStrategyGroup)
    private var isMultiNodeMode: Boolean = false
    private var backingMultiGroupId: Long = 0L
    private val selectedMultiProxyIds = LinkedHashSet<Long>()
    private var selectedMultiMode: Int = ProxyStrategyGroup.TYPE_URLTEST
    private var selectedMultiPinnedId: Long = 0L
    private var selectedMultiPinnedName: String = ""
    private var selectedMultiPinnedUuid: String = ""
    private var multiNodeCandidatesCache: List<ProxyEntity> = emptyList()
    private var selectedMultiIntervalSec: Int = ProxyStrategyGroup.DEFAULT_INTERVAL_SEC
    private var selectedMultiToleranceMs: Int = ProxyStrategyGroup.DEFAULT_TOLERANCE_MS
    private var strictModeEnabled: Boolean = false

    private val appPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val picked = result.data?.getStringArrayListExtra(
                DiversionQuickAssignActivity.EXTRA_SELECTED_PACKAGES
            ) ?: return@registerForActivityResult
            selectedPackages.clear()
            selectedPackages.addAll(picked)
            refreshAppsSummary()
            updateHybridBanner()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutDiversionRuleEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        (0 until binding.root.childCount)
            .map { binding.root.getChildAt(it) }
            .firstOrNull { it is androidx.core.widget.NestedScrollView }
            ?.let { io.nekohasekai.sagernet.utils.AdaptiveLayout.applyReadableHorizontalPadding(it, maxWidthDp = 760) }

        val ruleId = intent.getLongExtra(EXTRA_RULE_ID, 0L)
        isNew = ruleId <= 0L

        binding.toolbar.setNavigationIcon(R.drawable.ic_navigation_close)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.title = getString(
            if (isNew) R.string.diversion_new_rule_title else R.string.diversion_edit_rule_title
        )
        binding.toolbar.inflateMenu(R.menu.diversion_edit_menu)
        binding.toolbar.menu.findItem(R.id.action_diversion_delete)?.isVisible = !isNew
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_diversion_save -> {
                    attemptSave()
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
            selectedMultiProxyIds.clear()
            picked.forEach { selectedMultiProxyIds.add(it) }
            if (selectedMultiPinnedId !in selectedMultiProxyIds) {
                selectedMultiPinnedId = 0L
                selectedMultiPinnedName = ""
                selectedMultiPinnedUuid = ""
            }
            refreshMultiNodeUI()
        }

        setupQuickDomainChips()
        setupListeners()
        loadInitialState(ruleId)
    }

    private fun setupQuickDomainChips() {
        val quickDomains = listOf(
            "geosite:openai",
            "geosite:youtube",
            "geosite:netflix",
            "geosite:telegram",
            "geosite:google",
            "geosite:cn",
        )
        for (item in quickDomains) {
            val chip = Chip(this).apply {
                text = item
                setOnClickListener {
                    val existing = binding.editDomains.text?.toString()?.trim().orEmpty()
                    val lines = existing.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    if (item !in lines) {
                        val updated = if (existing.isEmpty()) item else "$existing\n$item"
                        binding.editDomains.setText(updated)
                        binding.editDomains.setSelection(updated.length)
                    }
                }
            }
            binding.domainQuickChips.addView(chip)
        }
    }

    private fun setupListeners() {
        binding.targetTypeChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            if (id == R.id.chip_target_multi_nodes) {
                isMultiNodeMode = true
                selectedOutboundType = DiversionRule.TARGET_STRATEGY_GROUP
                updateTargetPickerUI()
                return@setOnCheckedStateChangeListener
            }
            val newType = when (id) {
                R.id.chip_target_provider -> DiversionRule.TARGET_PROVIDER
                R.id.chip_target_strategy -> DiversionRule.TARGET_STRATEGY_GROUP
                R.id.chip_target_node -> DiversionRule.TARGET_PROXY
                R.id.chip_target_direct -> DiversionRule.TARGET_DIRECT
                R.id.chip_target_block -> DiversionRule.TARGET_BLOCK
                else -> DiversionRule.TARGET_DEFAULT_PROXY
            }
            if (isMultiNodeMode || newType != selectedOutboundType) {
                isMultiNodeMode = false
                selectedOutboundType = newType
                selectedTargetId = 0L
                selectedTargetNameHint = ""
                selectedTargetUuidHint = ""
            }
            updateTargetPickerUI()
        }

        binding.multiNodeModeChips.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedMultiMode = when (checkedIds.firstOrNull()) {
                R.id.chip_multi_manual -> ProxyStrategyGroup.TYPE_SELECTOR
                R.id.chip_multi_failover -> ProxyStrategyGroup.TYPE_FAILOVER
                else -> ProxyStrategyGroup.TYPE_URLTEST
            }
            updateMultiPinnedButtonVisibility()
        }

        binding.btnPickMultiNodes.setOnClickListener {
            DiversionNodePickerBottomSheet.newInstance(selectedMultiProxyIds)
                .show(supportFragmentManager, DiversionNodePickerBottomSheet.TAG)
        }

        binding.btnPickMultiPinnedNode.setOnClickListener {
            showMultiNodePinDialog()
        }

        binding.providerModeChips.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedProviderMode = when (checkedIds.firstOrNull()) {
                R.id.chip_prov_selector -> ProxyStrategyGroup.TYPE_SELECTOR
                R.id.chip_prov_failover -> ProxyStrategyGroup.TYPE_FAILOVER
                else -> ProxyStrategyGroup.TYPE_URLTEST
            }
        }

        binding.btnPickTarget.setOnClickListener {
            showTargetPickerDialog()
        }

        binding.btnSelectApps.setOnClickListener {
            appPickerLauncher.launch(
                Intent(this, DiversionQuickAssignActivity::class.java).apply {
                    putExtra(DiversionQuickAssignActivity.EXTRA_PICKER_MODE, true)
                    putStringArrayListExtra(
                        DiversionQuickAssignActivity.EXTRA_SELECTED_PACKAGES,
                        ArrayList(selectedPackages)
                    )
                }
            )
        }

        binding.editDomains.addTextChangedListener { updateHybridBanner() }
        binding.editIp.addTextChangedListener { updateHybridBanner() }
    }

    private fun loadInitialState(ruleId: Long) {
        lifecycleScope.launch {
            val loadedPair = withContext(Dispatchers.IO) {
                val rule = if (ruleId > 0L) SagerDatabase.diversionRuleDao.getById(ruleId) else null
                val sg = if (rule != null && rule.outboundType == DiversionRule.TARGET_STRATEGY_GROUP && rule.targetId > 0L) {
                    SagerDatabase.strategyGroupDao.getById(rule.targetId)
                } else null
                rule to sg
            }
            val loaded = loadedPair.first
            val loadedSg = loadedPair.second
            if (loaded != null) {
                editingRule = loaded.copy()
                selectedPackages.clear()
                selectedPackages.addAll(loaded.packages)
                selectedOutboundType = loaded.outboundType
                selectedTargetId = loaded.targetId
                selectedProviderMode = loaded.providerMode
                selectedTargetNameHint = loaded.targetNameHint
                selectedTargetUuidHint = loaded.targetUuidHint

                if (loadedSg != null && loadedSg.isPureMultiNodeGroup()) {
                    isMultiNodeMode = true
                    backingMultiGroupId = loadedSg.id
                    selectedMultiProxyIds.clear()
                    selectedMultiProxyIds.addAll(loadedSg.extraProxyIdList())
                    selectedMultiMode = loadedSg.strategyType
                    selectedMultiPinnedId = loadedSg.selectedProxyId
                    selectedMultiPinnedName = loadedSg.selectedProxyName
                    selectedMultiPinnedUuid = loadedSg.selectedProxyUuid
                    selectedMultiIntervalSec = loadedSg.intervalSec
                    selectedMultiToleranceMs = loadedSg.toleranceMs
                } else {
                    isMultiNodeMode = false
                    backingMultiGroupId = 0L
                }
            } else {
                val prefillPkgs = intent.getStringArrayListExtra(EXTRA_PREFILL_PACKAGES)
                if (!prefillPkgs.isNullOrEmpty()) {
                    selectedPackages.addAll(prefillPkgs)
                }
                val prefillProv = intent.getLongExtra(EXTRA_PREFILL_PROVIDER_ID, 0L)
                if (prefillProv > 0L) {
                    selectedOutboundType = DiversionRule.TARGET_PROVIDER
                    selectedTargetId = prefillProv
                } else {
                    selectedOutboundType = DiversionRule.TARGET_DEFAULT_PROXY
                }
                editingRule = DiversionRule(enabled = true)
            }

            strictModeEnabled = if (editingRule.id > 0L) DiversionManager.isRuleStrictMode(editingRule.id) else false
            binding.editName.setText(editingRule.name)
            binding.switchEnabled.isChecked = editingRule.enabled
            binding.switchStrictMode.isChecked = strictModeEnabled
            binding.editMultiInterval.setText(selectedMultiIntervalSec.toString())
            binding.editMultiTolerance.setText(selectedMultiToleranceMs.toString())
            binding.editDomains.setText(editingRule.domains)
            binding.editIp.setText(editingRule.ip)

            val chipId = if (isMultiNodeMode) {
                R.id.chip_target_multi_nodes
            } else {
                when (selectedOutboundType) {
                    DiversionRule.TARGET_PROVIDER -> R.id.chip_target_provider
                    DiversionRule.TARGET_STRATEGY_GROUP -> R.id.chip_target_strategy
                    DiversionRule.TARGET_PROXY -> R.id.chip_target_node
                    DiversionRule.TARGET_DIRECT -> R.id.chip_target_direct
                    DiversionRule.TARGET_BLOCK -> R.id.chip_target_block
                    else -> R.id.chip_target_default
                }
            }
            binding.targetTypeChips.check(chipId)

            val multiModeChipId = when (selectedMultiMode) {
                ProxyStrategyGroup.TYPE_SELECTOR -> R.id.chip_multi_manual
                ProxyStrategyGroup.TYPE_FAILOVER -> R.id.chip_multi_failover
                else -> R.id.chip_multi_auto
            }
            binding.multiNodeModeChips.check(multiModeChipId)

            val provModeChipId = when (selectedProviderMode) {
                ProxyStrategyGroup.TYPE_SELECTOR -> R.id.chip_prov_selector
                ProxyStrategyGroup.TYPE_FAILOVER -> R.id.chip_prov_failover
                else -> R.id.chip_prov_urltest
            }
            binding.providerModeChips.check(provModeChipId)

            updateTargetPickerUI()
            refreshMultiNodeUI()
            refreshAppsSummary()
            updateHybridBanner()
        }
    }

    private fun updateMultiPinnedButtonVisibility() {
        binding.btnPickMultiPinnedNode.isVisible =
            isMultiNodeMode && selectedMultiMode == ProxyStrategyGroup.TYPE_SELECTOR && selectedMultiProxyIds.isNotEmpty()
        binding.multiNodeUrltestParams.isVisible =
            isMultiNodeMode && selectedMultiMode != ProxyStrategyGroup.TYPE_SELECTOR
        binding.multiToleranceLayout.isVisible =
            isMultiNodeMode && selectedMultiMode == ProxyStrategyGroup.TYPE_URLTEST
    }

    private fun refreshMultiNodeUI() {
        val ids = selectedMultiProxyIds.toList()
        if (ids.isEmpty()) {
            multiNodeCandidatesCache = emptyList()
            binding.btnPickMultiNodes.text = getString(R.string.diversion_multi_node_empty_hint)
            binding.multiNodePreview.isVisible = false
            updateMultiPinnedButtonVisibility()
            return
        }
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val entitiesMap = SagerDatabase.proxyDao.getEntities(ids).associateBy { it.id }
                val ordered = ids.mapNotNull { entitiesMap[it] }
                val groupNames = SagerDatabase.groupDao.allGroups().associate { it.id to it.displayName() }
                ordered to groupNames
            }
            val ordered = loaded.first
            val groupNames = loaded.second
            multiNodeCandidatesCache = ordered
            val validIds = ordered.map { it.id }.toSet()
            selectedMultiProxyIds.retainAll(validIds)

            val providerCount = ordered.map { it.groupId }.distinct().size
            binding.btnPickMultiNodes.text = getString(
                R.string.diversion_multi_node_pick_btn,
                ordered.size,
                providerCount
            )
            if (ordered.isEmpty()) {
                binding.multiNodePreview.isVisible = false
            } else {
                val samples = ordered.take(6).joinToString(" · ") { p ->
                    val gName = groupNames[p.groupId]
                    if (!gName.isNullOrBlank()) "[$gName] ${p.displayName()}" else p.displayName()
                }
                binding.multiNodePreview.text = if (ordered.size > 6) "$samples …" else samples
                binding.multiNodePreview.isVisible = true
            }

            val pinned = ordered.firstOrNull { it.id == selectedMultiPinnedId }
                ?: ordered.firstOrNull { selectedMultiPinnedUuid.isNotBlank() && it.uuid == selectedMultiPinnedUuid }
                ?: ordered.firstOrNull { selectedMultiPinnedName.isNotBlank() && it.displayName() == selectedMultiPinnedName }
            if (pinned != null) {
                selectedMultiPinnedId = pinned.id
                selectedMultiPinnedName = pinned.displayName()
                selectedMultiPinnedUuid = pinned.uuid
                binding.btnPickMultiPinnedNode.text =
                    getString(R.string.diversion_multi_node_pin_label, pinned.displayName())
            } else {
                binding.btnPickMultiPinnedNode.text = getString(R.string.diversion_multi_node_pin_pick)
            }
            updateMultiPinnedButtonVisibility()
        }
    }

    private fun showMultiNodePinDialog() {
        val candidates = multiNodeCandidatesCache
        if (candidates.isEmpty()) {
            Toast.makeText(this, R.string.diversion_multi_node_error_empty, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val groupNames = withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.allGroups().associate { it.id to it.displayName() }
            }
            val labels = candidates.map { p ->
                val gName = groupNames[p.groupId].orEmpty()
                if (gName.isNotBlank()) "[$gName] ${p.displayName()}" else p.displayName()
            }.toTypedArray()
            MaterialAlertDialogBuilder(this@DiversionRuleEditActivity)
                .setTitle(R.string.diversion_multi_node_mode_manual)
                .setItems(labels) { _, which ->
                    val chosen = candidates[which]
                    selectedMultiPinnedId = chosen.id
                    selectedMultiPinnedName = chosen.displayName()
                    selectedMultiPinnedUuid = chosen.uuid
                    binding.btnPickMultiPinnedNode.text =
                        getString(R.string.diversion_multi_node_pin_label, chosen.displayName())
                }
                .showBlur()
        }
    }

    private fun updateTargetPickerUI() {
        binding.multiNodeContainer.isVisible = isMultiNodeMode
        updateMultiPinnedButtonVisibility()

        val needsTargetPicker = !isMultiNodeMode && selectedOutboundType in listOf(
            DiversionRule.TARGET_PROVIDER,
            DiversionRule.TARGET_STRATEGY_GROUP,
            DiversionRule.TARGET_PROXY,
        )
        binding.targetPickerContainer.isVisible = needsTargetPicker
        binding.providerModeContainer.isVisible =
            !isMultiNodeMode && selectedOutboundType == DiversionRule.TARGET_PROVIDER
        binding.strictModeContainer.isVisible = isMultiNodeMode || selectedOutboundType in listOf(
            DiversionRule.TARGET_PROVIDER,
            DiversionRule.TARGET_STRATEGY_GROUP,
            DiversionRule.TARGET_PROXY,
        )

        if (!needsTargetPicker) return

        lifecycleScope.launch {
            val label = withContext(Dispatchers.IO) {
                when (selectedOutboundType) {
                    DiversionRule.TARGET_PROVIDER -> {
                        if (selectedTargetId > 0L) {
                            SagerDatabase.groupDao.getById(selectedTargetId)?.displayName()
                        } else null
                    }
                    DiversionRule.TARGET_STRATEGY_GROUP -> {
                        if (selectedTargetId > 0L) {
                            SagerDatabase.strategyGroupDao.getById(selectedTargetId)?.displayName()
                        } else null
                    }
                    DiversionRule.TARGET_PROXY -> {
                        if (selectedTargetId > 0L) {
                            SagerDatabase.proxyDao.getById(selectedTargetId)?.displayName()
                                ?: selectedTargetNameHint.takeIf { it.isNotBlank() }
                        } else null
                    }
                    else -> null
                }
            }
            binding.btnPickTarget.text = label ?: getString(R.string.diversion_field_select_target)
        }
    }

    private fun showTargetPickerDialog() {
        lifecycleScope.launch {
            when (selectedOutboundType) {
                DiversionRule.TARGET_PROVIDER -> {
                    val providers = withContext(Dispatchers.IO) {
                        SagerDatabase.groupDao.allGroups().mapNotNull { g ->
                            val cnt = ProxyStrategyGroup.filterProxies(
                                SagerDatabase.proxyDao.getByGroup(g.id), "", ""
                            ).size
                            if (cnt > 0) g to cnt else null
                        }
                    }
                    if (providers.isEmpty()) {
                        Toast.makeText(
                            this@DiversionRuleEditActivity,
                            R.string.diversion_empty_providers,
                            Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }
                    val names = providers.map { (g, cnt) -> "${g.displayName()} ($cnt)" }.toTypedArray()
                    MaterialAlertDialogBuilder(this@DiversionRuleEditActivity)
                        .setTitle(R.string.diversion_target_provider)
                        .setItems(names) { _, which ->
                            selectedTargetId = providers[which].first.id
                            updateTargetPickerUI()
                        }
                        .showBlur()
                }

                DiversionRule.TARGET_STRATEGY_GROUP -> {
                    val groups = withContext(Dispatchers.IO) {
                        DiversionManager.getStrategyGroups()
                    }
                    if (groups.isEmpty()) {
                        Toast.makeText(
                            this@DiversionRuleEditActivity,
                            R.string.diversion_empty_strategies,
                            Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }
                    val names = groups.map {
                        "${it.displayName()} (${ProxyStrategyGroup.strategyTypeLabel(it.strategyType)})"
                    }.toTypedArray()
                    MaterialAlertDialogBuilder(this@DiversionRuleEditActivity)
                        .setTitle(R.string.diversion_target_strategy_group)
                        .setItems(names) { _, which ->
                            selectedTargetId = groups[which].id
                            updateTargetPickerUI()
                        }
                        .showBlur()
                }

                DiversionRule.TARGET_PROXY -> {
                    val nodes = withContext(Dispatchers.IO) {
                        val groupMap = SagerDatabase.groupDao.allGroups().associate { it.id to it.displayName() }
                        ProxyStrategyGroup.filterProxies(SagerDatabase.proxyDao.getAll(), "", "")
                            .map { p -> p to "[${groupMap[p.groupId] ?: ""}] ${p.displayName()}" }
                    }
                    if (nodes.isEmpty()) {
                        Toast.makeText(
                            this@DiversionRuleEditActivity,
                            R.string.diversion_empty_providers,
                            Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }
                    val labels = nodes.map { it.second }.toTypedArray()
                    MaterialAlertDialogBuilder(this@DiversionRuleEditActivity)
                        .setTitle(R.string.diversion_target_single_node)
                        .setItems(labels) { _, which ->
                            val picked = nodes[which].first
                            selectedTargetId = picked.id
                            selectedTargetNameHint = picked.displayName()
                            selectedTargetUuidHint = picked.uuid
                            updateTargetPickerUI()
                        }
                        .showBlur()
                }
            }
        }
    }

    private fun refreshAppsSummary() {
        val count = selectedPackages.size
        binding.selectedAppsSummary.text = if (count == 0) {
            getString(R.string.diversion_no_conditions)
        } else {
            getString(R.string.apps_message, count)
        }

        binding.editAppIconsRow.removeAllViews()
        if (count == 0) {
            binding.editAppIconsRow.isVisible = false
            return
        }
        binding.editAppIconsRow.isVisible = true
        val showList = selectedPackages.take(8)
        val size = dp2px(28)
        val margin = dp2px(6)
        for ((idx, pkg) in showList.withIndex()) {
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    if (idx > 0) marginStart = margin
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(
                    runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()
                )
            }
            binding.editAppIconsRow.addView(iv)
        }
    }

    private fun updateHybridBanner() {
        val hasApps = selectedPackages.isNotEmpty()
        val hasDomainsOrIp = !binding.editDomains.text.isNullOrBlank() ||
            !binding.editIp.text.isNullOrBlank()
        binding.hybridAndCard.isVisible = hasApps && hasDomainsOrIp
    }

    private fun attemptSave() {
        val name = binding.editName.text?.toString()?.trim().orEmpty()
        val domains = binding.editDomains.text?.toString()?.trim().orEmpty()
        val ip = binding.editIp.text?.toString()?.trim().orEmpty()

        if (selectedPackages.isEmpty() && domains.isBlank() && ip.isBlank()) {
            Toast.makeText(this, R.string.diversion_error_no_conditions, Toast.LENGTH_SHORT).show()
            return
        }

        if (isMultiNodeMode) {
            if (selectedMultiProxyIds.isEmpty()) {
                Toast.makeText(this, R.string.diversion_multi_node_error_empty, Toast.LENGTH_SHORT).show()
                return
            }
        } else {
            val needsTarget = selectedOutboundType in listOf(
                DiversionRule.TARGET_PROVIDER,
                DiversionRule.TARGET_STRATEGY_GROUP,
                DiversionRule.TARGET_PROXY,
            )
            if (needsTarget && selectedTargetId <= 0L) {
                Toast.makeText(this, R.string.diversion_error_no_target, Toast.LENGTH_SHORT).show()
                return
            }
        }

        val candidateRule = editingRule.copy(
            name = name,
            enabled = binding.switchEnabled.isChecked,
            packages = selectedPackages.toSet(),
            domains = domains,
            ip = ip,
            outboundType = if (isMultiNodeMode) DiversionRule.TARGET_STRATEGY_GROUP else selectedOutboundType,
            targetId = if (isMultiNodeMode) backingMultiGroupId else selectedTargetId,
            providerMode = if (isMultiNodeMode) selectedMultiMode else selectedProviderMode,
            targetNameHint = if (isMultiNodeMode) "" else selectedTargetNameHint,
            targetUuidHint = if (isMultiNodeMode) "" else selectedTargetUuidHint,
        )

        lifecycleScope.launch {
            // Check duplicate apps in pure-app diversion rules
            if (candidateRule.isPureAppRule()) {
                val conflicts = withContext(Dispatchers.IO) {
                    DiversionManager.findPureAppConflicts(candidateRule.packages, candidateRule.id)
                }
                if (conflicts.isNotEmpty()) {
                    val summary = conflicts.entries.joinToString("\n") { (otherRule, overlap) ->
                        val appNames = overlap.joinToString(", ") { pkg ->
                            runCatching {
                                packageManager.getApplicationLabel(
                                    packageManager.getApplicationInfo(pkg, 0)
                                ).toString()
                            }.getOrDefault(pkg)
                        }
                        "• ${otherRule.displayName()}: $appNames"
                    }
                    MaterialAlertDialogBuilder(this@DiversionRuleEditActivity)
                        .setTitle(R.string.diversion_duplicate_app_title)
                        .setMessage(getString(R.string.diversion_duplicate_app_msg, summary))
                        .setPositiveButton(R.string.diversion_duplicate_move) { _, _ ->
                            finalizeSave(candidateRule, conflicts)
                        }
                        .setNegativeButton(R.string.diversion_duplicate_keep) { _, _ ->
                            finalizeSave(candidateRule, emptyMap())
                        }
                        .showBlur()
                    return@launch
                }
            }
            finalizeSave(candidateRule, emptyMap())
        }
    }

    private fun finalizeSave(
        rule: DiversionRule,
        conflictsToStrip: Map<DiversionRule, Set<String>>,
    ) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                var ruleToSave = rule
                if (isMultiNodeMode) {
                    val existing = if (backingMultiGroupId > 0L) {
                        SagerDatabase.strategyGroupDao.getById(backingMultiGroupId)
                            ?.takeIf { it.isPureMultiNodeGroup() }
                    } else null
                    val sgName = rule.name.ifBlank { getString(R.string.diversion_target_multi_nodes) }
                    val pinnedProxy = if (selectedMultiMode == ProxyStrategyGroup.TYPE_SELECTOR) {
                        multiNodeCandidatesCache.firstOrNull {
                            selectedMultiPinnedId > 0L && it.id == selectedMultiPinnedId
                        } ?: multiNodeCandidatesCache.firstOrNull()
                    } else null
                    val sgPayload = (existing ?: ProxyStrategyGroup()).copy(
                        name = sgName,
                        enabled = rule.enabled,
                        strategyType = selectedMultiMode,
                        providerGroupIds = "",
                        extraProxyIds = selectedMultiProxyIds.joinToString(","),
                        includeFilter = "",
                        excludeFilter = "",
                        selectedProxyId = pinnedProxy?.id ?: 0L,
                        selectedProxyName = pinnedProxy?.displayName().orEmpty(),
                        selectedProxyUuid = pinnedProxy?.uuid.orEmpty(),
                        intervalSec = binding.editMultiInterval.text?.toString()?.trim()?.toIntOrNull()?.coerceAtLeast(30)
                            ?: ProxyStrategyGroup.DEFAULT_INTERVAL_SEC,
                        toleranceMs = binding.editMultiTolerance.text?.toString()?.trim()?.toIntOrNull()?.coerceAtLeast(10)
                            ?: ProxyStrategyGroup.DEFAULT_TOLERANCE_MS,
                        interruptExistConnections = existing?.interruptExistConnections ?: true,
                    )
                    val savedSgId = if (existing == null) {
                        DiversionManager.createStrategyGroup(sgPayload).id
                    } else {
                        DiversionManager.updateStrategyGroup(sgPayload)
                        existing.id
                    }
                    backingMultiGroupId = savedSgId
                    ruleToSave = rule.copy(
                        outboundType = DiversionRule.TARGET_STRATEGY_GROUP,
                        targetId = savedSgId,
                        providerMode = selectedMultiMode,
                    )
                }

                for ((other, overlap) in conflictsToStrip) {
                    val updatedOther = other.copy(packages = other.packages - overlap)
                    if (updatedOther.hasConditions()) {
                        DiversionManager.updateRule(updatedOther)
                    } else {
                        DiversionManager.deleteRule(other)
                    }
                }
                val savedRuleId = if (ruleToSave.id <= 0L) {
                    DiversionManager.createRule(ruleToSave).id
                } else {
                    DiversionManager.updateRule(ruleToSave)
                    ruleToSave.id
                }
                val supportsStrict = isMultiNodeMode || ruleToSave.outboundType in listOf(
                    DiversionRule.TARGET_PROVIDER,
                    DiversionRule.TARGET_STRATEGY_GROUP,
                    DiversionRule.TARGET_PROXY,
                )
                DiversionManager.setRuleStrictMode(savedRuleId, supportsStrict && binding.switchStrictMode.isChecked)
            }
            if (DataStore.serviceState.connected) {
                Toast.makeText(
                    this@DiversionRuleEditActivity,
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
                        DiversionManager.deleteRule(editingRule)
                    }
                    if (DataStore.serviceState.connected) {
                        Toast.makeText(
                            this@DiversionRuleEditActivity,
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
