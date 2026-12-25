package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.database.DiversionRule
import io.nekohasekai.sagernet.databinding.LayoutDiversionQuickAssignBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionQuickAssignItemBinding
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.utils.showBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DiversionQuickAssignActivity : ThemedActivity() {

    companion object {
        const val EXTRA_PICKER_MODE = "picker_mode"
        const val EXTRA_SELECTED_PACKAGES = "selected_packages"
        const val EXTRA_PREFILL_PROVIDER_ID = "prefill_provider_id"

        private const val FILTER_ALL = 0
        private const val FILTER_ASSIGNED = 1
        private const val FILTER_UNASSIGNED = 2
    }

    private data class AppEntry(
        val packageName: String,
        val label: String,
        val isSystem: Boolean,
        val assignedSummary: String?,
        val iconLoader: () -> Drawable?,
    )

    private lateinit var binding: LayoutDiversionQuickAssignBinding

    private var pickerMode: Boolean = false
    private var prefillProviderId: Long = 0L
    private var filterMode: Int = FILTER_ALL
    private var showSystemApps: Boolean = false
    private var searchQuery: String = ""

    private var allApps: List<AppEntry> = emptyList()
    private var visibleApps: List<AppEntry> = emptyList()
    private val selectedPackages = LinkedHashSet<String>()
    private val iconCache = HashMap<String, Drawable?>()

    private lateinit var adapter: AppAssignAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutDiversionQuickAssignBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pickerMode = intent.getBooleanExtra(EXTRA_PICKER_MODE, false)
        prefillProviderId = intent.getLongExtra(EXTRA_PREFILL_PROVIDER_ID, 0L)
        intent.getStringArrayListExtra(EXTRA_SELECTED_PACKAGES)?.let {
            selectedPackages.addAll(it)
        }

        binding.toolbar.setNavigationIcon(R.drawable.ic_navigation_close)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.title = getString(
            if (pickerMode) R.string.diversion_app_picker_title else R.string.diversion_quick_assign_title
        )

        adapter = AppAssignAdapter()
        io.nekohasekai.sagernet.utils.AdaptiveLayout.attachAdaptiveGrid(
            binding.quickAssignList,
            minItemWidthDp = 320,
            maxSpan = 3,
        )
        binding.quickAssignList.adapter = adapter

        if (pickerMode) {
            binding.btnAssignExisting.isVisible = false
            binding.btnAssignNew.isVisible = false
            binding.btnPickerDone.isVisible = true
            binding.bottomActionBar.isVisible = true
        }

        setupControls()
        loadApps()
    }

    private fun setupControls() {
        binding.editSearchApps.addTextChangedListener { editable ->
            searchQuery = editable?.toString()?.trim().orEmpty()
            applyFilter()
        }

        binding.appFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            filterMode = when (checkedIds.firstOrNull()) {
                R.id.chip_filter_assigned -> FILTER_ASSIGNED
                R.id.chip_filter_unassigned -> FILTER_UNASSIGNED
                else -> FILTER_ALL
            }
            applyFilter()
        }

        binding.chipShowSystem.setOnCheckedChangeListener { _, isChecked ->
            showSystemApps = isChecked
            applyFilter()
        }

        binding.btnPickerDone.setOnClickListener {
            setResult(
                Activity.RESULT_OK,
                Intent().putStringArrayListExtra(EXTRA_SELECTED_PACKAGES, ArrayList(selectedPackages))
            )
            finish()
        }

        binding.btnAssignExisting.setOnClickListener {
            showAssignToExistingRuleDialog()
        }

        binding.btnAssignNew.setOnClickListener {
            startActivity(
                Intent(this, DiversionRuleEditActivity::class.java).apply {
                    putStringArrayListExtra(
                        DiversionRuleEditActivity.EXTRA_PREFILL_PACKAGES,
                        ArrayList(selectedPackages)
                    )
                    if (prefillProviderId > 0L) {
                        putExtra(DiversionRuleEditActivity.EXTRA_PREFILL_PROVIDER_ID, prefillProviderId)
                    }
                }
            )
            finish()
        }

        updateBottomBar()
    }

    private fun loadApps() {
        binding.quickAssignLoading.isVisible = true
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                PackageCache.reload()
                val rules = DiversionManager.getRules()
                val pkgToRules = HashMap<String, MutableList<DiversionRule>>()
                for (r in rules) {
                    for (pkg in r.packages) {
                        pkgToRules.getOrPut(pkg) { mutableListOf() }.add(r)
                    }
                }
                val pm = packageManager
                PackageCache.installedPackages.entries
                    .filter { it.key != BuildConfig.APPLICATION_ID }
                    .mapNotNull { (pkg, pkgInfo) ->
                        val ai = pkgInfo.applicationInfo ?: return@mapNotNull null
                        val label = ai.loadLabel(pm).toString()
                        val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        val assigned = pkgToRules[pkg]?.joinToString(" · ") {
                            "${it.displayName()} → ${it.displayTarget()}"
                        }
                        AppEntry(
                            packageName = pkg,
                            label = label,
                            isSystem = isSys,
                            assignedSummary = assigned,
                            iconLoader = { runCatching { ai.loadIcon(pm) }.getOrNull() }
                        )
                    }
                    .sortedWith(
                        compareBy<AppEntry>(
                            { it.packageName !in selectedPackages },
                            { it.assignedSummary == null },
                            { it.label.lowercase() }
                        )
                    )
            }
            allApps = loaded
            binding.quickAssignLoading.isVisible = false
            applyFilter()
        }
    }

    private fun applyFilter() {
        val q = searchQuery
        visibleApps = allApps.filter { app ->
            if (!showSystemApps && app.isSystem && app.packageName !in selectedPackages && app.assignedSummary == null) {
                return@filter false
            }
            when (filterMode) {
                FILTER_ASSIGNED -> if (app.assignedSummary == null) return@filter false
                FILTER_UNASSIGNED -> if (app.assignedSummary != null) return@filter false
            }
            if (q.isNotEmpty()) {
                app.label.contains(q, ignoreCase = true) ||
                    app.packageName.contains(q, ignoreCase = true) ||
                    (app.assignedSummary?.contains(q, ignoreCase = true) == true)
            } else {
                true
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun updateBottomBar() {
        val count = selectedPackages.size
        binding.selectedCountText.text = getString(R.string.diversion_selected_apps_count, count)
        binding.bottomActionBar.isVisible = pickerMode || count > 0
        binding.btnAssignExisting.isEnabled = count > 0
        binding.btnAssignNew.isEnabled = count > 0
    }

    private fun showAssignToExistingRuleDialog() {
        lifecycleScope.launch {
            val rules = withContext(Dispatchers.IO) { DiversionManager.getRules() }
            if (rules.isEmpty()) {
                Toast.makeText(
                    this@DiversionQuickAssignActivity,
                    R.string.diversion_empty_rules,
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            val labels = rules.map { "${it.displayName()} → ${it.displayTarget()}" }.toTypedArray()
            MaterialAlertDialogBuilder(this@DiversionQuickAssignActivity)
                .setTitle(R.string.diversion_assign_to_existing)
                .setItems(labels) { _, which ->
                    assignSelectedToRule(rules[which])
                }
                .showBlur()
        }
    }

    private fun assignSelectedToRule(targetRule: DiversionRule) {
        val toAdd = selectedPackages.toSet()
        lifecycleScope.launch {
            val updatedTarget = targetRule.copy(packages = targetRule.packages + toAdd)
            if (updatedTarget.isPureAppRule()) {
                val conflicts = withContext(Dispatchers.IO) {
                    DiversionManager.findPureAppConflicts(toAdd, targetRule.id)
                }
                if (conflicts.isNotEmpty()) {
                    val summary = conflicts.entries.joinToString("\n") { (other, overlap) ->
                        "• ${other.displayName()} (${overlap.size})"
                    }
                    MaterialAlertDialogBuilder(this@DiversionQuickAssignActivity)
                        .setTitle(R.string.diversion_duplicate_app_title)
                        .setMessage(getString(R.string.diversion_duplicate_app_msg, summary))
                        .setPositiveButton(R.string.diversion_duplicate_move) { _, _ ->
                            commitAssign(updatedTarget, conflicts)
                        }
                        .setNegativeButton(R.string.diversion_duplicate_keep) { _, _ ->
                            commitAssign(updatedTarget, emptyMap())
                        }
                        .showBlur()
                    return@launch
                }
            }
            commitAssign(updatedTarget, emptyMap())
        }
    }

    private fun commitAssign(
        updatedTarget: DiversionRule,
        conflictsToStrip: Map<DiversionRule, Set<String>>,
    ) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                for ((other, overlap) in conflictsToStrip) {
                    val stripped = other.copy(packages = other.packages - overlap)
                    if (stripped.hasConditions()) {
                        DiversionManager.updateRule(stripped)
                    } else {
                        DiversionManager.deleteRule(other)
                    }
                }
                DiversionManager.updateRule(updatedTarget)
            }
            if (DataStore.serviceState.connected) {
                Toast.makeText(
                    this@DiversionQuickAssignActivity,
                    R.string.diversion_need_reload_hint,
                    Toast.LENGTH_SHORT
                ).show()
            }
            finish()
        }
    }

    private inner class AppAssignAdapter : RecyclerView.Adapter<AppAssignAdapter.Holder>() {

        inner class Holder(val b: LayoutDiversionQuickAssignItemBinding) :
            RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            return Holder(
                LayoutDiversionQuickAssignItemBinding.inflate(layoutInflater, parent, false)
            )
        }

        override fun getItemCount(): Int = visibleApps.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = visibleApps[position]
            val b = holder.b
            b.appName.text = item.label
            b.appPackage.text = item.packageName
            b.appCurrentAssignment.text = item.assignedSummary
                ?: getString(R.string.diversion_unassigned_label)
            b.appCurrentAssignment.alpha = if (item.assignedSummary != null) 1.0f else 0.65f

            val cachedIcon = iconCache[item.packageName]
            if (cachedIcon != null) {
                b.appIcon.setImageDrawable(cachedIcon)
            } else {
                b.appIcon.setImageResource(R.drawable.ic_baseline_android_24)
                lifecycleScope.launch(Dispatchers.IO) {
                    val d = item.iconLoader()
                    iconCache[item.packageName] = d
                    withContext(Dispatchers.Main) {
                        if (holder.bindingAdapterPosition == position && d != null) {
                            b.appIcon.setImageDrawable(d)
                        }
                    }
                }
            }

            val checked = item.packageName in selectedPackages
            b.appCheckbox.isChecked = checked

            b.appItemCard.setOnClickListener {
                if (item.packageName in selectedPackages) {
                    selectedPackages.remove(item.packageName)
                } else {
                    selectedPackages.add(item.packageName)
                }
                b.appCheckbox.isChecked = item.packageName in selectedPackages
                updateBottomBar()
            }
        }
    }
}
