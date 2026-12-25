package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.databinding.LayoutDiversionConnectionItemBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionInspectorBinding
import io.nekohasekai.sagernet.databinding.LayoutDiversionTrafficItemBinding
import io.nekohasekai.sagernet.utils.DiversionClashApi
import io.nekohasekai.sagernet.utils.showBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DiversionInspectorActivity : ThemedActivity() {

    private lateinit var binding: LayoutDiversionInspectorBinding

    private var runtimeSnapshot: DiversionClashApi.RuntimeSnapshot? = null
    private var allConnections: List<DiversionClashApi.ConnectionItem> = emptyList()
    private var visibleConnections: List<DiversionClashApi.ConnectionItem> = emptyList()
    private var trafficItems: List<DiversionClashApi.TrafficGroupSummary> = emptyList()
    private var trafficGrandTotal: Long = 1L
    private var filterQuery: String = ""
    private var autoRefreshJob: Job? = null

    private var testerSelectedPackage: String = ""

    private lateinit var connAdapter: ConnectionAdapter
    private lateinit var trafficAdapter: TrafficAdapter

    private val testerAppPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val picked = result.data?.getStringArrayListExtra(
                DiversionQuickAssignActivity.EXTRA_SELECTED_PACKAGES
            )
            testerSelectedPackage = picked?.firstOrNull().orEmpty()
            updateTesterAppButton()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutDiversionInspectorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationIcon(R.drawable.ic_navigation_close)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.menu.add(0, 1, 0, R.string.diversion_action_refresh_status)
            .setIcon(R.drawable.ic_baseline_refresh_24)
            .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM)
        binding.toolbar.menu.add(0, 2, 1, R.string.diversion_exit_ip_check)
            .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER)
        binding.toolbar.menu.add(0, 3, 2, R.string.diversion_inspector_close_all)
            .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER)

        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    refreshLiveData()
                    true
                }
                2 -> {
                    checkExitIp()
                    true
                }
                3 -> {
                    closeAllConnections()
                    true
                }
                else -> false
            }
        }

        binding.inspectorTabs.addTab(binding.inspectorTabs.newTab().setText(R.string.diversion_inspector_tab_connections))
        binding.inspectorTabs.addTab(binding.inspectorTabs.newTab().setText(R.string.diversion_inspector_tab_traffic))
        binding.inspectorTabs.addTab(binding.inspectorTabs.newTab().setText(R.string.diversion_inspector_tab_tester))
        binding.inspectorTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                binding.inspectorFlipper.displayedChild = tab.position
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        connAdapter = ConnectionAdapter()
        io.nekohasekai.sagernet.utils.AdaptiveLayout.attachAdaptiveGrid(
            binding.connRecycler,
            minItemWidthDp = 320,
            maxSpan = 3,
        )
        binding.connRecycler.adapter = connAdapter

        trafficAdapter = TrafficAdapter()
        io.nekohasekai.sagernet.utils.AdaptiveLayout.attachAdaptiveGrid(
            binding.trafficRecycler,
            minItemWidthDp = 320,
            maxSpan = 3,
        )
        binding.trafficRecycler.adapter = trafficAdapter

        binding.editConnFilter.addTextChangedListener {
            filterQuery = it?.toString()?.trim().orEmpty()
            applyConnectionFilter()
        }

        binding.switchAutoRefresh.isChecked = true
        binding.switchAutoRefresh.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) startAutoRefresh() else stopAutoRefresh()
        }

        binding.btnTesterPickApp.setOnClickListener {
            testerAppPicker.launch(
                Intent(this, DiversionQuickAssignActivity::class.java).apply {
                    putExtra(DiversionQuickAssignActivity.EXTRA_PICKER_MODE, true)
                    if (testerSelectedPackage.isNotBlank()) {
                        putStringArrayListExtra(
                            DiversionQuickAssignActivity.EXTRA_SELECTED_PACKAGES,
                            arrayListOf(testerSelectedPackage)
                        )
                    }
                }
            )
        }
        binding.btnTesterClearApp.setOnClickListener {
            testerSelectedPackage = ""
            updateTesterAppButton()
        }
        binding.btnRunTester.setOnClickListener {
            runRouteTester()
        }

        updateTesterAppButton()
        refreshLiveData()
    }

    override fun onResume() {
        super.onResume()
        if (binding.switchAutoRefresh.isChecked) {
            startAutoRefresh()
        }
    }

    override fun onPause() {
        stopAutoRefresh()
        super.onPause()
    }

    private fun startAutoRefresh() {
        stopAutoRefresh()
        autoRefreshJob = lifecycleScope.launch {
            while (isActive) {
                refreshLiveData()
                delay(2500L)
            }
        }
    }

    private fun stopAutoRefresh() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
    }

    private fun refreshLiveData() {
        lifecycleScope.launch {
            if (!DiversionClashApi.isAvailable()) {
                binding.connSummaryText.text = getString(R.string.diversion_inspector_offline)
                binding.trafficTotalSummary.text = getString(R.string.diversion_inspector_offline)
                allConnections = emptyList()
                trafficItems = emptyList()
                applyConnectionFilter()
                binding.trafficEmptyView.isVisible = true
                trafficAdapter.notifyDataSetChanged()
                return@launch
            }
            val rSnap = DiversionClashApi.fetchSnapshot()
            val cSnap = DiversionClashApi.fetchConnections()
            runtimeSnapshot = rSnap
            if (cSnap == null) {
                binding.connSummaryText.text = getString(R.string.diversion_inspector_offline)
                return@launch
            }

            allConnections = cSnap.connections.sortedByDescending { it.upload + it.download }
            val upStr = Formatter.formatFileSize(this@DiversionInspectorActivity, cSnap.uploadTotal)
            val downStr = Formatter.formatFileSize(this@DiversionInspectorActivity, cSnap.downloadTotal)
            binding.connSummaryText.text = getString(
                R.string.diversion_inspector_summary,
                allConnections.size,
                upStr,
                downStr
            )
            binding.trafficTotalSummary.text = getString(
                R.string.diversion_inspector_traffic_summary,
                upStr,
                downStr
            )

            val aggregated = withContext(Dispatchers.IO) {
                DiversionClashApi.aggregateTrafficByGroup(cSnap, rSnap)
            }
            trafficItems = aggregated
            trafficGrandTotal = aggregated.sumOf { it.total }.coerceAtLeast(1L)
            binding.trafficEmptyView.isVisible = aggregated.isEmpty()
            trafficAdapter.notifyDataSetChanged()

            applyConnectionFilter()
        }
    }

    private fun applyConnectionFilter() {
        val q = filterQuery.lowercase()
        visibleConnections = if (q.isEmpty()) {
            allConnections
        } else {
            allConnections.filter { c ->
                c.targetDisplay().lowercase().contains(q) ||
                    c.processPath.lowercase().contains(q) ||
                    c.rule.lowercase().contains(q) ||
                    c.rulePayload.lowercase().contains(q) ||
                    c.chains.any { it.lowercase().contains(q) }
            }
        }
        binding.connEmptyView.isVisible = visibleConnections.isEmpty()
        connAdapter.notifyDataSetChanged()
    }

    private fun closeAllConnections() {
        lifecycleScope.launch {
            val ok = DiversionClashApi.closeAllConnections()
            Toast.makeText(
                this@DiversionInspectorActivity,
                if (ok) R.string.diversion_inspector_closed_all else R.string.diversion_hotswitch_failed,
                Toast.LENGTH_SHORT
            ).show()
            refreshLiveData()
        }
    }

    private fun checkExitIp() {
        Toast.makeText(this, R.string.diversion_exit_ip_checking, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val info = DiversionClashApi.probeExitIp()
            if (isFinishing || isDestroyed) return@launch
            if (info != null) {
                MaterialAlertDialogBuilder(this@DiversionInspectorActivity)
                    .setTitle(R.string.diversion_exit_ip_title)
                    .setMessage(info.formatted())
                    .setPositiveButton(android.R.string.ok, null)
                    .showBlur()
            } else {
                Toast.makeText(
                    this@DiversionInspectorActivity,
                    R.string.diversion_exit_ip_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun updateTesterAppButton() {
        if (testerSelectedPackage.isBlank()) {
            binding.btnTesterPickApp.text = getString(R.string.diversion_tester_pick_app)
            binding.btnTesterClearApp.isVisible = false
        } else {
            val appName = runCatching {
                packageManager.getApplicationLabel(
                    packageManager.getApplicationInfo(testerSelectedPackage, 0)
                ).toString()
            }.getOrDefault(testerSelectedPackage)
            binding.btnTesterPickApp.text = "$appName ($testerSelectedPackage)"
            binding.btnTesterClearApp.isVisible = true
        }
    }

    private fun runRouteTester() {
        val domain = binding.editTesterDomain.text?.toString()?.trim().orEmpty()
        val ip = binding.editTesterIp.text?.toString()?.trim().orEmpty()
        if (testerSelectedPackage.isBlank() && domain.isBlank() && ip.isBlank()) {
            Toast.makeText(this, R.string.diversion_tester_empty_input, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                DiversionManager.simulateRoute(testerSelectedPackage, domain, ip)
            }
            binding.testerResultCard.isVisible = true
            binding.testerResultTitle.text = if (result.matchedRule != null) {
                getString(R.string.diversion_tester_matched, result.matchedRule.displayName())
            } else {
                getString(R.string.diversion_tester_unmatched)
            }
            binding.testerResultTarget.text = getString(
                R.string.diversion_tester_target_result,
                result.resolvedOutboundLabel
            )
            binding.testerResultReason.text = result.matchReason
        }
    }

    private inner class ConnectionAdapter : RecyclerView.Adapter<ConnectionAdapter.VH>() {

        inner class VH(val b: LayoutDiversionConnectionItemBinding) :
            RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutDiversionConnectionItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = visibleConnections.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val c = visibleConnections[position]
            val b = holder.b
            b.connHost.text = c.targetDisplay()
            b.connNetwork.text = c.network.uppercase()

            val procInfo = c.processPath.takeIf { it.isNotBlank() }?.let { "[$it] " } ?: ""
            val ruleText = listOf(c.rule, c.rulePayload).filter { it.isNotBlank() }.joinToString(": ")
            b.connRule.text = "$procInfo${ruleText.ifBlank { "default" }}"

            val chainLabels = c.chains.reversed().map { tag ->
                DiversionClashApi.resolveChainLabel(tag, runtimeSnapshot)
            }
            b.connChain.text = chainLabels.joinToString(" → ")

            val up = Formatter.formatFileSize(this@DiversionInspectorActivity, c.upload)
            val down = Formatter.formatFileSize(this@DiversionInspectorActivity, c.download)
            b.connTraffic.text = "↑$up ↓$down"

            b.root.setOnClickListener {
                MaterialAlertDialogBuilder(this@DiversionInspectorActivity)
                    .setTitle(c.targetDisplay())
                    .setMessage(getString(R.string.diversion_inspector_close_confirm))
                    .setPositiveButton(R.string.yes) { _, _ ->
                        lifecycleScope.launch {
                            DiversionClashApi.closeConnection(c.id)
                            refreshLiveData()
                        }
                    }
                    .setNegativeButton(R.string.no, null)
                    .showBlur()
            }
        }
    }

    private inner class TrafficAdapter : RecyclerView.Adapter<TrafficAdapter.VH>() {

        inner class VH(val b: LayoutDiversionTrafficItemBinding) :
            RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutDiversionTrafficItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = trafficItems.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = trafficItems[position]
            val b = holder.b
            b.trafficGroupName.text = item.displayName
            b.trafficGroupTotal.text = Formatter.formatFileSize(this@DiversionInspectorActivity, item.total)
            val up = Formatter.formatFileSize(this@DiversionInspectorActivity, item.upload)
            val down = Formatter.formatFileSize(this@DiversionInspectorActivity, item.download)
            val pct = ((item.total * 100L) / trafficGrandTotal).toInt().coerceIn(0, 100)
            b.trafficGroupDetail.text = getString(
                R.string.diversion_inspector_traffic_item_detail,
                item.connectionCount,
                up,
                down,
                pct
            )
            b.trafficGroupProgress.progress = pct
        }
    }
}
