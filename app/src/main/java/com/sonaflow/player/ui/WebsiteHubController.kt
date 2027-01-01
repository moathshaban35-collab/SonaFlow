package com.sonaflow.player.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.size.Scale
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.sonaflow.player.R
import com.sonaflow.player.data.db.WebsiteEntity
import com.sonaflow.player.data.db.WebsiteItemEntity
import com.sonaflow.player.data.db.WebsiteSyncLogEntity
import com.sonaflow.player.data.model.DownloadMediaType
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.databinding.DialogEditWebsiteBinding
import com.sonaflow.player.databinding.LayoutWebsitesHubBinding
import com.sonaflow.player.databinding.SheetSyncLogsBinding
import com.sonaflow.player.ui.adapters.ConnectedWebsitesAdapter
import com.sonaflow.player.ui.adapters.WebsiteItemsAdapter
import com.sonaflow.player.ui.adapters.WebsiteSectionRow
import com.sonaflow.player.webengine.ExtractionStrategy
import com.sonaflow.player.webengine.UrlSecurityValidator
import com.sonaflow.player.webengine.WebsiteCategoryLink
import com.sonaflow.player.webengine.WebsiteContentType
import com.sonaflow.player.webengine.WebsiteDetailResult
import com.sonaflow.player.webengine.WebsiteIntegrationRepository
import com.sonaflow.player.webengine.WebsiteJsonCodec
import com.sonaflow.player.webengine.WebsiteSyncStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Self-contained UI controller for the Dynamic Website Integration System:
 * - View 1: Add Website + Management Dashboard (with actionable diagnostics & Sync Logs)
 * - View 2: Auto-Generated Dedicated Website Section (Adaptive Grid/List, Categories, Search, Pagination)
 * - View 3: Native Content Detail Page (Full Body, Gallery, Authorized Media Playback, Internal Link Stack)
 * - View 4: Embedded Website Mode (Sandboxed in-app browser fallback with SSRF guard for embedding-permitted sites)
 */
class WebsiteHubController(
    private val context: Context,
    private val binding: LayoutWebsitesHubBinding,
    private val repository: WebsiteIntegrationRepository,
    private val scope: LifecycleCoroutineScope,
    private val onPlayDirectMedia: (TrackItem) -> Unit,
    private val onPlayYouTubeUrl: (String) -> Unit,
    private val onWebsiteCountChanged: (Int) -> Unit
) {
    private enum class HubMode { CLOSED, DASHBOARD, SECTION, DETAIL, EMBEDDED }

    private var mode: HubMode = HubMode.CLOSED
    private var websitesList: List<WebsiteEntity> = emptyList()
    private var activeWebsite: WebsiteEntity? = null
    private var activeSectionAllItems: List<WebsiteItemEntity> = emptyList()
    private var selectedCategoryName: String? = null // null = All
    private var activeCategoryNextUrl: String? = null
    private var currentSearchQuery: String = ""
    private var isLoadingMorePage = false
    private var embeddedLaunchedFromSection = false

    private val detailBackStack = ArrayDeque<Pair<String, String>>() // (url, fallbackTitle)
    private var activeDetailUrl: String = ""
    private var activeDetailTitle: String = ""
    private var currentEmbeddedUrl: String = ""

    private var observeWebsitesJob: Job? = null
    private var observeItemsJob: Job? = null
    private var addWebsiteJob: Job? = null
    private var syncJob: Job? = null
    private var pageLoadJob: Job? = null
    private var detailLoadJob: Job? = null

    private lateinit var dashboardAdapter: ConnectedWebsitesAdapter
    private lateinit var sectionItemsAdapter: WebsiteItemsAdapter

    val isOpen: Boolean get() = mode != HubMode.CLOSED

    fun initialize() {
        setupDashboard()
        setupSectionView()
        setupDetailView()
        setupEmbeddedView()
        observeWebsites()
    }

    fun openDashboard() {
        pauseEmbeddedWebViewIfActive()
        mode = HubMode.DASHBOARD
        binding.root.isVisible = true
        binding.websitesDashboardView.isVisible = true
        binding.websiteSectionView.isVisible = false
        binding.websiteDetailView.isVisible = false
        binding.websiteEmbeddedView.isVisible = false
    }

    fun close() {
        if (mode == HubMode.CLOSED) return
        pauseEmbeddedWebViewIfActive()
        mode = HubMode.CLOSED
        observeItemsJob?.cancel()
        pageLoadJob?.cancel()
        detailLoadJob?.cancel()
        detailBackStack.clear()
        binding.root.isVisible = false
    }

    fun handleBackPressed(): Boolean {
        return when (mode) {
            HubMode.CLOSED -> false
            HubMode.EMBEDDED -> {
                if (binding.webViewEmbedded.canGoBack()) {
                    binding.webViewEmbedded.goBack()
                } else {
                    val site = activeWebsite
                    pauseEmbeddedWebViewIfActive()
                    if (embeddedLaunchedFromSection && site != null && site.itemCount > 0) {
                        showSectionViewOnly()
                    } else {
                        openDashboard()
                    }
                }
                true
            }
            HubMode.DETAIL -> {
                if (detailBackStack.isNotEmpty()) {
                    val (prevUrl, prevTitle) = detailBackStack.removeLast()
                    openDetailInternal(prevUrl, prevTitle, pushCurrent = false, forceRefresh = false)
                } else {
                    showSectionViewOnly()
                }
                true
            }
            HubMode.SECTION -> {
                openDashboard()
                true
            }
            HubMode.DASHBOARD -> {
                close()
                true
            }
        }
    }

    fun destroy() {
        observeWebsitesJob?.cancel()
        observeItemsJob?.cancel()
        addWebsiteJob?.cancel()
        syncJob?.cancel()
        pageLoadJob?.cancel()
        detailLoadJob?.cancel()
        runCatching {
            binding.webViewEmbedded.stopLoading()
            binding.webViewEmbedded.loadUrl("about:blank")
            binding.webViewEmbedded.clearHistory()
            binding.webViewEmbedded.destroy()
        }
    }

    private fun pauseEmbeddedWebViewIfActive() {
        if (mode == HubMode.EMBEDDED) {
            runCatching {
                binding.webViewEmbedded.stopLoading()
                binding.webViewEmbedded.onPause()
            }
        }
    }

    // ==================== DASHBOARD & ADD WEBSITE ====================

    private fun setupDashboard() {
        dashboardAdapter = ConnectedWebsitesAdapter(
            onOpenSection = { site -> openWebsiteEntry(site) },
            onSync = { site -> triggerSyncWebsite(site) },
            onViewLogs = { site -> showSyncLogsSheet(site) },
            onEdit = { site -> showEditWebsiteDialog(site) },
            onDelete = { site -> confirmDeleteWebsite(site) }
        )

        binding.rvConnectedWebsites.layoutManager = LinearLayoutManager(context)
        binding.rvConnectedWebsites.adapter = dashboardAdapter
        binding.rvConnectedWebsites.setItemViewCacheSize(12)

        binding.btnWebsitesBack.setOnClickListener { close() }

        binding.btnPasteWebsiteUrl.setOnClickListener {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
            if (text.isNotBlank()) {
                binding.etWebsiteUrl.setText(text)
                binding.etWebsiteUrl.setSelection(text.length)
            } else {
                Toast.makeText(context, "الحافظة فارغة", Toast.LENGTH_SHORT).show()
            }
        }

        binding.etWebsiteUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                submitAddWebsite()
                true
            } else false
        }

        binding.btnAddWebsite.setOnClickListener { submitAddWebsite() }

        binding.btnSyncAllWebsites.setOnClickListener {
            if (websitesList.isEmpty()) {
                Toast.makeText(context, "لا توجد مواقع متصلة لمزامنتها", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            syncJob?.cancel()
            syncJob = scope.launch {
                Toast.makeText(context, "جاري مزامنة جميع المواقع (${websitesList.size})...", Toast.LENGTH_SHORT).show()
                val okCount = repository.syncAllWebsites()
                Toast.makeText(
                    context,
                    "اكتملت المزامنة: تم تحديث $okCount من أصل ${websitesList.size} موقع",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun observeWebsites() {
        observeWebsitesJob?.cancel()
        observeWebsitesJob = scope.launch {
            repository.observeWebsites().collectLatest { list ->
                websitesList = list
                dashboardAdapter.submitList(list)
                binding.tvWebsitesDashboardCount.text = "${list.size} موقع"
                binding.websitesEmptyState.isVisible = list.isEmpty()
                binding.rvConnectedWebsites.isVisible = list.isNotEmpty()
                onWebsiteCountChanged(list.size)

                // Keep active open section / embedded view in sync when background/manual sync updates metadata
                activeWebsite?.let { active ->
                    val fresh = list.firstOrNull { it.id == active.id }
                    if (fresh != null) {
                        activeWebsite = fresh
                        if (mode == HubMode.SECTION) {
                            renderSectionHeader(fresh)
                            renderSectionCategories(fresh)
                        } else if (mode == HubMode.EMBEDDED) {
                            binding.tvEmbeddedTitle.text = fresh.name
                            binding.btnEmbeddedSwitchStructured.isVisible = fresh.itemCount > 0
                        }
                    } else if (mode == HubMode.SECTION || mode == HubMode.DETAIL || mode == HubMode.EMBEDDED) {
                        openDashboard()
                    }
                }
            }
        }
    }

    private fun submitAddWebsite() {
        val rawUrl = binding.etWebsiteUrl.text.toString().trim()
        if (rawUrl.isBlank()) {
            Toast.makeText(context, "يرجى لصق رابط الموقع أولاً", Toast.LENGTH_SHORT).show()
            return
        }
        hideKeyboard(binding.etWebsiteUrl)

        addWebsiteJob?.cancel()
        addWebsiteJob = scope.launch {
            binding.btnAddWebsite.isEnabled = false
            binding.btnAddWebsite.alpha = 0.6f
            binding.websiteAnalysisProgressRow.isVisible = true
            binding.tvWebsiteAnalysisStage.text = "جاري الاتصال وتحليل الموقع..."

            try {
                val createdSite = repository.addAndAnalyzeWebsite(
                    rawUrl = rawUrl,
                    onStage = { stageMsg ->
                        withContext(Dispatchers.Main) {
                            binding.tvWebsiteAnalysisStage.text = stageMsg
                        }
                    }
                )
                binding.etWebsiteUrl.setText("")
                val type = WebsiteContentType.fromCode(createdSite.contentType)
                val toastMsg = when {
                    createdSite.itemCount > 0 ->
                        "تم إنشاء ${type.sectionTitle} لـ ${createdSite.name} (${createdSite.itemCount} عنصر)"
                    createdSite.embeddedModeActive && createdSite.embeddingAllowed ->
                        "تم تفعيل وضع التصفح المدمج الآمن لـ ${createdSite.name}"
                    else ->
                        createdSite.extractionStatus.ifBlank { "تم حفظ ${createdSite.name} بدون عناصر منظمة" }
                }
                Toast.makeText(context, toastMsg, Toast.LENGTH_LONG).show()
                openWebsiteEntry(createdSite)
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    e.message ?: "تعذر تحليل الموقع — تحقق من الرابط أو صلاحيات الوصول",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                binding.btnAddWebsite.isEnabled = true
                binding.btnAddWebsite.alpha = 1f
                binding.websiteAnalysisProgressRow.isVisible = false
            }
        }
    }

    private fun openWebsiteEntry(site: WebsiteEntity) {
        if (site.embeddedModeActive && site.embeddingAllowed && site.itemCount == 0) {
            openEmbeddedMode(site, launchedFromSection = false)
        } else {
            openWebsiteSection(site)
        }
    }

    private fun triggerSyncWebsite(site: WebsiteEntity) {
        syncJob?.cancel()
        syncJob = scope.launch {
            try {
                val diff = repository.syncWebsite(site.id)
                val fresh = repository.getWebsiteById(site.id)
                val msg = when {
                    fresh != null && fresh.itemCount == 0 && fresh.embeddedModeActive ->
                        "وضع التصفح المدمج جاهز لـ ${fresh.name}"
                    fresh != null && fresh.itemCount == 0 ->
                        fresh.extractionStatus.ifBlank { "لم يتم استخراج عناصر جديدة (${site.name})" }
                    diff.addedCount > 0 || diff.updatedCount > 0 || diff.removedCount > 0 ->
                        "تم التحديث: +${diff.addedCount} جديد • ${diff.updatedCount} محدّث"
                    else ->
                        "المحتوى محدّث بالفعل (${site.name})"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "فشلت المزامنة", Toast.LENGTH_LONG).show()
            } finally {
                binding.sectionSwipeRefresh.isRefreshing = false
            }
        }
    }

    private fun showSyncLogsSheet(site: WebsiteEntity) {
        val sheetBinding = SheetSyncLogsBinding.inflate(LayoutInflater.from(context))
        val dialog = BottomSheetDialog(context)
        dialog.setContentView(sheetBinding.root)

        sheetBinding.tvSyncLogsTitle.text = context.getString(R.string.websites_sync_logs_title)
        sheetBinding.tvSyncLogsSubtitle.text = "${site.name} • ${site.canonicalBaseUrl}"
        sheetBinding.btnCloseSyncLogs.setOnClickListener { dialog.dismiss() }

        scope.launch {
            val logs = repository.getSyncLogs(site.id)
            sheetBinding.syncLogsContainer.removeAllViews()
            sheetBinding.tvSyncLogsEmpty.isVisible = logs.isEmpty()

            val fmt = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.US)
            for (log in logs) {
                sheetBinding.syncLogsContainer.addView(buildSyncLogRow(log, fmt))
            }
        }
        dialog.show()
    }

    private fun buildSyncLogRow(log: WebsiteSyncLogEntity, fmt: SimpleDateFormat): View {
        val syncStatus = WebsiteSyncStatus.fromCode(log.status)
        val strategy = ExtractionStrategy.fromCode(log.methodUsed)
        val statusColor = ContextCompat.getColor(
            context,
            when (syncStatus) {
                WebsiteSyncStatus.SUCCESS -> R.color.status_success
                WebsiteSyncStatus.PARTIAL, WebsiteSyncStatus.NO_CONTENT -> R.color.status_offline
                WebsiteSyncStatus.FAILED -> R.color.status_error
                else -> R.color.text_secondary
            }
        )

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_espresso_card)
            setPadding(dpToPx(12), dpToPx(10), dpToPx(12), dpToPx(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpToPx(8) }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val statusTv = TextView(context).apply {
            text = "${syncStatus.arabicLabel} • ${strategy.arabicLabel}"
            setTextColor(statusColor)
            textSize = 12f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val timeTv = TextView(context).apply {
            text = "${fmt.format(Date(log.timestampMs))} (${log.durationMs}ms)"
            setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            textSize = 10.5f
            textDirection = View.TEXT_DIRECTION_LTR
        }
        topRow.addView(statusTv)
        topRow.addView(timeTv)
        card.addView(topRow)

        val countsTv = TextView(context).apply {
            text = "الإجمالي: ${log.totalItems} • +${log.addedCount} جديد • ~${log.updatedCount} محدّث • -${log.removedCount} محذوف"
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpToPx(4) }
        }
        card.addView(countsTv)

        if (log.diagnosticMessage.isNotBlank()) {
            val diagTv = TextView(context).apply {
                text = log.diagnosticMessage
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dpToPx(4) }
            }
            card.addView(diagTv)
        }

        return card
    }

    private fun showEditWebsiteDialog(site: WebsiteEntity) {
        val dlgBinding = DialogEditWebsiteBinding.inflate(LayoutInflater.from(context))
        dlgBinding.etEditWebsiteName.setText(site.name)
        dlgBinding.etEditWebsiteUrl.setText(site.url)

        val dialog = AlertDialog.Builder(context)
            .setView(dlgBinding.root)
            .create()

        dlgBinding.btnCancelEditWebsite.setOnClickListener { dialog.dismiss() }
        dlgBinding.btnSaveEditWebsite.setOnClickListener {
            val newName = dlgBinding.etEditWebsiteName.text.toString().trim()
            val newUrl = dlgBinding.etEditWebsiteUrl.text.toString().trim()
            if (newUrl.isBlank()) {
                Toast.makeText(context, "الرابط لا يمكن أن يكون فارغاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            dialog.dismiss()
            syncJob?.cancel()
            syncJob = scope.launch {
                try {
                    val updated = repository.editWebsite(site.id, newName, newUrl)
                    Toast.makeText(context, "تم تحديث ${updated.name} بنجاح", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, e.message ?: "تعذر تعديل الموقع", Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }

    private fun confirmDeleteWebsite(site: WebsiteEntity) {
        AlertDialog.Builder(context)
            .setTitle("حذف قسم ${site.name}؟")
            .setMessage("سيتم حذف الموقع وجميع العناصر المخزنة لهذا القسم من التطبيق.")
            .setPositiveButton("حذف") { _, _ ->
                scope.launch {
                    repository.deleteWebsite(site.id)
                    Toast.makeText(context, "تم حذف ${site.name}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // ==================== AUTO-GENERATED DEDICATED WEBSITE SECTION ====================

    private fun setupSectionView() {
        sectionItemsAdapter = WebsiteItemsAdapter { item ->
            openItemDetail(item)
        }
        binding.rvSectionItems.adapter = sectionItemsAdapter
        binding.rvSectionItems.setItemViewCacheSize(16)

        binding.btnSectionBack.setOnClickListener { openDashboard() }
        binding.btnSectionEmbeddedToggle.setOnClickListener {
            activeWebsite?.let { site ->
                if (site.embeddingAllowed) {
                    openEmbeddedMode(site, launchedFromSection = true)
                } else {
                    Toast.makeText(context, "هذا الموقع لا يسمح بالتصفح المدمج", Toast.LENGTH_SHORT).show()
                }
            }
        }
        binding.btnSectionSync.setOnClickListener {
            activeWebsite?.let {
                binding.sectionSwipeRefresh.isRefreshing = true
                triggerSyncWebsite(it)
            }
        }
        binding.btnSectionEdit.setOnClickListener {
            activeWebsite?.let { showEditWebsiteDialog(it) }
        }

        binding.sectionSwipeRefresh.setColorSchemeColors(ContextCompat.getColor(context, R.color.citrus_orange))
        binding.sectionSwipeRefresh.setProgressBackgroundColorSchemeColor(
            ContextCompat.getColor(context, R.color.surface_card_elevated)
        )
        binding.sectionSwipeRefresh.setOnRefreshListener {
            activeWebsite?.let { triggerSyncWebsite(it) } ?: run {
                binding.sectionSwipeRefresh.isRefreshing = false
            }
        }

        binding.etSectionSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                currentSearchQuery = s?.toString().orEmpty().trim()
                binding.btnClearSectionSearch.isVisible = currentSearchQuery.isNotEmpty()
                renderFilteredSectionItems()
            }
        })

        binding.etSectionSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard(binding.etSectionSearch)
                val site = activeWebsite
                val q = currentSearchQuery
                if (site != null && q.length >= 2 && site.apiBaseUrl.isNotBlank()) {
                    scope.launch {
                        binding.sectionLoadingBar.isVisible = true
                        runCatching { repository.searchLiveAndPersist(site, q) }
                        binding.sectionLoadingBar.isVisible = false
                        renderFilteredSectionItems()
                    }
                }
                true
            } else false
        }

        binding.btnClearSectionSearch.setOnClickListener {
            binding.etSectionSearch.setText("")
            currentSearchQuery = ""
            renderFilteredSectionItems()
        }

        // Infinite-scroll pagination listener
        binding.rvSectionItems.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || isLoadingMorePage || currentSearchQuery.isNotBlank()) return
                val site = activeWebsite ?: return
                val nextUrl = (activeCategoryNextUrl ?: site.nextPageUrl).takeIf { it.isNotBlank() } ?: return
                val lm = recyclerView.layoutManager ?: return
                val total = lm.itemCount
                val lastVisible = when (lm) {
                    is GridLayoutManager -> lm.findLastVisibleItemPosition()
                    is LinearLayoutManager -> lm.findLastVisibleItemPosition()
                    else -> -1
                }
                if (lastVisible >= total - 4) {
                    loadNextPaginationPage(site, nextUrl)
                }
            }
        })
    }

    private fun openWebsiteSection(site: WebsiteEntity) {
        pauseEmbeddedWebViewIfActive()
        activeWebsite = site
        selectedCategoryName = null
        activeCategoryNextUrl = null
        currentSearchQuery = ""
        isLoadingMorePage = false
        binding.etSectionSearch.setText("")

        // Dynamically choose Grid vs Editorial List layout according to auto-classified content type!
        val type = WebsiteContentType.fromCode(site.contentType)
        val useGrid = type.prefersGridLayout
        sectionItemsAdapter.useGridCards = useGrid
        binding.rvSectionItems.layoutManager = if (useGrid) {
            GridLayoutManager(context, 2).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        return if (sectionItemsAdapter.currentList.getOrNull(position) is WebsiteSectionRow.LoadingFooter) 2 else 1
                    }
                }
            }
        } else {
            LinearLayoutManager(context)
        }

        renderSectionHeader(site)
        renderSectionCategories(site)
        showSectionViewOnly()

        observeItemsJob?.cancel()
        observeItemsJob = scope.launch {
            repository.observeItemsForWebsite(site.id).collectLatest { items ->
                activeSectionAllItems = items
                renderSectionCategories(activeWebsite ?: site)
                renderFilteredSectionItems()
            }
        }
    }

    private fun showSectionViewOnly() {
        pauseEmbeddedWebViewIfActive()
        mode = HubMode.SECTION
        binding.root.isVisible = true
        binding.websitesDashboardView.isVisible = false
        binding.websiteSectionView.isVisible = true
        binding.websiteDetailView.isVisible = false
        binding.websiteEmbeddedView.isVisible = false
    }

    private fun renderSectionHeader(site: WebsiteEntity) {
        val type = WebsiteContentType.fromCode(site.contentType)
        val method = ExtractionStrategy.fromCode(site.extractionMethod)
        binding.tvSectionTitle.text = site.name
        binding.tvSectionSubtitle.text = "${type.badgeIcon} ${type.sectionTitle} • ${method.arabicLabel} • ${site.itemCount} عنصر"
        binding.btnSectionEmbeddedToggle.isVisible = site.embeddingAllowed

        binding.tvSectionFaviconInitial.text = site.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "W"
        if (site.faviconUrl.isNotBlank()) {
            binding.ivSectionFavicon.isVisible = true
            binding.ivSectionFavicon.load(site.faviconUrl) {
                size(80, 80)
                scale(Scale.FILL)
                listener(onError = { _, _ -> binding.ivSectionFavicon.isVisible = false })
            }
        } else {
            binding.ivSectionFavicon.isVisible = false
        }

        if (!site.lastError.isNullOrBlank()) {
            binding.tvSectionWarningBanner.isVisible = true
            binding.tvSectionWarningBanner.text = site.lastError
        } else {
            binding.tvSectionWarningBanner.isVisible = false
        }
    }

    private fun renderSectionCategories(site: WebsiteEntity) {
        val decoded = WebsiteJsonCodec.decodeCategories(site.categoriesJson)
        val itemCategories = activeSectionAllItems
            .map { it.category.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .filter { cat -> decoded.none { it.name.equals(cat, ignoreCase = true) } }
            .map { WebsiteCategoryLink(it, "") }

        val allCategories = (decoded + itemCategories).take(14)
        val container = binding.sectionCategoriesContainer
        container.removeAllViews()

        binding.sectionCategoriesScroll.isVisible = allCategories.isNotEmpty()
        if (allCategories.isEmpty()) return

        container.addView(
            createCategoryChip("الكل", selected = selectedCategoryName == null) {
                selectedCategoryName = null
                activeCategoryNextUrl = null
                renderSectionCategories(site)
                renderFilteredSectionItems()
            }
        )

        for (cat in allCategories) {
            val isSelected = selectedCategoryName.equals(cat.name, ignoreCase = true)
            container.addView(
                createCategoryChip(cat.name, selected = isSelected) {
                    selectedCategoryName = cat.name
                    renderSectionCategories(site)
                    renderFilteredSectionItems()

                    // If category has a real URL and few cached items, dynamically crawl it!
                    val existingInCat = activeSectionAllItems.count { it.category.equals(cat.name, true) }
                    if (cat.url.isNotBlank() && existingInCat < 4) {
                        fetchCategoryContent(site, cat)
                    }
                }
            )
        }
    }

    private fun fetchCategoryContent(site: WebsiteEntity, cat: WebsiteCategoryLink) {
        pageLoadJob?.cancel()
        pageLoadJob = scope.launch {
            binding.sectionLoadingBar.isVisible = true
            runCatching {
                repository.loadCategoryOrNextPage(
                    website = site,
                    pageUrl = cat.url,
                    categoryName = cat.name,
                    updateWebsiteNextPage = false
                )
            }.onSuccess { (_, nextUrl) ->
                activeCategoryNextUrl = nextUrl
            }.onFailure { err ->
                Toast.makeText(context, err.message ?: "تعذر تحميل تصنيف ${cat.name}", Toast.LENGTH_SHORT).show()
            }
            binding.sectionLoadingBar.isVisible = false
        }
    }

    private fun loadNextPaginationPage(site: WebsiteEntity, nextUrl: String) {
        isLoadingMorePage = true
        renderFilteredSectionItems()
        pageLoadJob?.cancel()
        pageLoadJob = scope.launch {
            runCatching {
                repository.loadCategoryOrNextPage(
                    website = site,
                    pageUrl = nextUrl,
                    categoryName = selectedCategoryName.orEmpty(),
                    updateWebsiteNextPage = selectedCategoryName == null
                )
            }.onSuccess { (_, newNextUrl) ->
                if (selectedCategoryName != null) {
                    activeCategoryNextUrl = newNextUrl
                }
            }
            isLoadingMorePage = false
            renderFilteredSectionItems()
        }
    }

    private fun renderFilteredSectionItems() {
        val cat = selectedCategoryName
        val query = currentSearchQuery.lowercase(Locale.US)

        val filtered = activeSectionAllItems.filter { item ->
            val catMatch = cat == null || item.category.equals(cat, ignoreCase = true)
            val queryMatch = query.isBlank() ||
                item.title.lowercase(Locale.US).contains(query) ||
                item.summary.lowercase(Locale.US).contains(query) ||
                item.category.lowercase(Locale.US).contains(query) ||
                item.author.lowercase(Locale.US).contains(query) ||
                item.priceText.lowercase(Locale.US).contains(query)
            catMatch && queryMatch
        }

        val rows = buildList {
            for (item in filtered) {
                add(WebsiteSectionRow.Content(item))
            }
            if (isLoadingMorePage) {
                add(WebsiteSectionRow.LoadingFooter)
            }
        }
        sectionItemsAdapter.submitList(rows)
        binding.sectionEmptyState.isVisible = filtered.isEmpty() && !isLoadingMorePage && !binding.sectionLoadingBar.isVisible
        binding.tvSectionEmptyText.text = if (query.isNotBlank()) {
            "لا توجد نتائج مطابقة لـ \"$currentSearchQuery\""
        } else {
            "لا توجد عناصر في هذا التصنيف حالياً — اسحب للتحديث"
        }
    }

    // ==================== VIEW 4: EMBEDDED WEBSITE MODE (SANDBOXED BROWSER FALLBACK) ====================

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupEmbeddedView() {
        binding.webViewEmbedded.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        binding.webViewEmbedded.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString().orEmpty()
                val safe = runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(target) }.getOrNull()
                if (safe == null) {
                    Toast.makeText(context, "تم حظر رابط غير آمن لحماية الجهاز", Toast.LENGTH_SHORT).show()
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (!url.isNullOrBlank()) {
                    currentEmbeddedUrl = url
                    binding.tvEmbeddedCurrentUrl.text = url
                }
                binding.embeddedProgressBar.isVisible = true
                updateEmbeddedNavButtons()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank()) {
                    currentEmbeddedUrl = url
                    binding.tvEmbeddedCurrentUrl.text = url
                }
                binding.embeddedProgressBar.isVisible = false
                updateEmbeddedNavButtons()
            }
        }

        binding.webViewEmbedded.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.embeddedProgressBar.progress = newProgress
                binding.embeddedProgressBar.isVisible = newProgress in 1..99
            }
        }

        binding.btnEmbeddedBack.setOnClickListener {
            val site = activeWebsite
            pauseEmbeddedWebViewIfActive()
            if (embeddedLaunchedFromSection && site != null && site.itemCount > 0) {
                showSectionViewOnly()
            } else {
                openDashboard()
            }
        }

        binding.btnEmbeddedSwitchStructured.setOnClickListener {
            activeWebsite?.let { site ->
                scope.launch { repository.setEmbeddedModeActive(site.id, false) }
                openWebsiteSection(site.copy(embeddedModeActive = false))
            }
        }

        binding.btnEmbeddedReload.setOnClickListener {
            binding.webViewEmbedded.reload()
        }

        binding.btnEmbeddedOpenExternal.setOnClickListener {
            val urlToOpen = currentEmbeddedUrl.ifBlank { activeWebsite?.url.orEmpty() }
            val safeUrl = runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(urlToOpen) }.getOrNull()
            if (safeUrl != null) {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
                }.onFailure {
                    Toast.makeText(context, "لا يوجد متصفح متاح لفتح الرابط", Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.btnWebBack.setOnClickListener {
            if (binding.webViewEmbedded.canGoBack()) {
                binding.webViewEmbedded.goBack()
            }
        }

        binding.btnWebForward.setOnClickListener {
            if (binding.webViewEmbedded.canGoForward()) {
                binding.webViewEmbedded.goForward()
            }
        }
    }

    private fun openEmbeddedMode(site: WebsiteEntity, launchedFromSection: Boolean) {
        if (!site.embeddingAllowed) {
            Toast.makeText(context, "هذا الموقع لا يسمح بالتضمين داخل التطبيق", Toast.LENGTH_LONG).show()
            return
        }
        val safeUrl = runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(site.url) }.getOrNull()
        if (safeUrl == null) {
            Toast.makeText(context, "الرابط غير صالح للتصفح المدمج", Toast.LENGTH_SHORT).show()
            return
        }

        activeWebsite = site
        embeddedLaunchedFromSection = launchedFromSection
        currentEmbeddedUrl = safeUrl
        mode = HubMode.EMBEDDED

        binding.root.isVisible = true
        binding.websitesDashboardView.isVisible = false
        binding.websiteSectionView.isVisible = false
        binding.websiteDetailView.isVisible = false
        binding.websiteEmbeddedView.isVisible = true

        binding.tvEmbeddedTitle.text = site.name
        binding.tvEmbeddedCurrentUrl.text = safeUrl
        binding.btnEmbeddedSwitchStructured.isVisible = site.itemCount > 0

        binding.webViewEmbedded.onResume()
        binding.webViewEmbedded.loadUrl(safeUrl)
        updateEmbeddedNavButtons()

        scope.launch {
            if (!site.embeddedModeActive) {
                repository.setEmbeddedModeActive(site.id, true)
            }
        }
    }

    private fun updateEmbeddedNavButtons() {
        val canBack = binding.webViewEmbedded.canGoBack()
        val canFwd = binding.webViewEmbedded.canGoForward()
        binding.btnWebBack.isEnabled = canBack
        binding.btnWebBack.alpha = if (canBack) 1f else 0.35f
        binding.btnWebForward.isEnabled = canFwd
        binding.btnWebForward.alpha = if (canFwd) 1f else 0.35f
    }

    // ==================== DEDICATED NATIVE CONTENT DETAIL PAGE ====================

    private fun openItemDetail(item: WebsiteItemEntity) {
        detailBackStack.clear()
        openDetailInternal(item.url, item.title, pushCurrent = false, forceRefresh = false)
    }

    private fun openDetailInternal(
        url: String,
        fallbackTitle: String,
        pushCurrent: Boolean,
        forceRefresh: Boolean
    ) {
        val site = activeWebsite ?: return
        if (pushCurrent && activeDetailUrl.isNotBlank() && !activeDetailUrl.equals(url, true)) {
            detailBackStack.addLast(activeDetailUrl to activeDetailTitle)
        }

        activeDetailUrl = url
        activeDetailTitle = fallbackTitle
        mode = HubMode.DETAIL

        binding.websitesDashboardView.isVisible = false
        binding.websiteSectionView.isVisible = false
        binding.websiteEmbeddedView.isVisible = false
        binding.websiteDetailView.isVisible = true
        binding.tvDetailHeaderTitle.text = site.name
        binding.tvDetailTitle.text = fallbackTitle
        binding.detailScrollView.scrollTo(0, 0)
        binding.detailLoadingBar.isVisible = true
        binding.detailBodyContainer.removeAllViews()
        binding.detailBadgesContainer.removeAllViews()
        binding.detailRelatedLinksContainer.removeAllViews()
        binding.detailGalleryContainer.removeAllViews()
        binding.detailHeroCard.isVisible = false
        binding.btnDetailPlayMedia.isVisible = false
        binding.detailBadgesScroll.isVisible = false
        binding.detailGalleryScroll.isVisible = false
        binding.detailRelatedSection.isVisible = false
        binding.tvDetailMeta.isVisible = false

        detailLoadJob?.cancel()
        detailLoadJob = scope.launch {
            runCatching {
                repository.loadOrFetchDetail(site.id, url, forceRefresh = forceRefresh)
            }.onSuccess { detail ->
                binding.detailLoadingBar.isVisible = false
                renderDetailContent(site, detail)
            }.onFailure { err ->
                binding.detailLoadingBar.isVisible = false
                val cachedItem = activeSectionAllItems.firstOrNull { it.url.equals(url, true) }
                if (cachedItem != null) {
                    renderDetailContent(
                        site,
                        WebsiteDetailResult(
                            url = cachedItem.url,
                            title = cachedItem.title,
                            bodyParagraphs = listOfNotNull(
                                cachedItem.summary.takeIf { it.isNotBlank() },
                                "ملاحظة: ${err.message ?: "تعذر تحميل الصفحة الكاملة حالياً"}"
                            ),
                            heroImageUrl = cachedItem.imageUrl,
                            galleryImages = emptyList(),
                            author = cachedItem.author,
                            publishedAtText = cachedItem.publishedAtText,
                            category = cachedItem.category,
                            priceText = cachedItem.priceText,
                            ratingText = cachedItem.ratingText,
                            durationText = cachedItem.durationText,
                            mediaUrl = cachedItem.mediaUrl,
                            mediaType = cachedItem.mediaType,
                            relatedLinks = WebsiteJsonCodec.decodeRelatedLinks(cachedItem.relatedLinksJson)
                        )
                    )
                } else {
                    Toast.makeText(context, err.message ?: "تعذر تحميل تفاصيل الصفحة", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun setupDetailView() {
        binding.btnDetailBack.setOnClickListener { handleBackPressed() }
        binding.btnDetailRefresh.setOnClickListener {
            if (activeDetailUrl.isNotBlank()) {
                openDetailInternal(activeDetailUrl, activeDetailTitle, pushCurrent = false, forceRefresh = true)
            }
        }
        binding.btnDetailOpenExternal.setOnClickListener {
            val safeUrl = runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(activeDetailUrl) }.getOrNull()
            if (safeUrl != null) {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
                }.onFailure {
                    Toast.makeText(context, "لا يوجد متصفح متاح لفتح الرابط", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderDetailContent(site: WebsiteEntity, detail: WebsiteDetailResult) {
        activeDetailTitle = detail.title.ifBlank { activeDetailTitle }
        binding.tvDetailTitle.text = activeDetailTitle

        // Hero Image
        if (detail.heroImageUrl.isNotBlank()) {
            binding.detailHeroCard.isVisible = true
            binding.ivDetailHeroImage.load(detail.heroImageUrl) {
                size(900, 500)
                scale(Scale.FILL)
                placeholder(R.drawable.bg_thumb_placeholder)
                error(R.drawable.bg_thumb_placeholder)
            }
        } else {
            binding.detailHeroCard.isVisible = false
        }

        // Legally Authorized In-App Media Playback Button
        if (detail.mediaUrl.isNotBlank() && detail.mediaType.isNotBlank()) {
            binding.btnDetailPlayMedia.isVisible = true
            binding.tvDetailPlayMedia.text = when (detail.mediaType) {
                "AUDIO" -> context.getString(R.string.websites_play_audio)
                else -> context.getString(R.string.websites_play_video)
            }
            binding.btnDetailPlayMedia.setOnClickListener {
                if (detail.mediaType == "YOUTUBE") {
                    onPlayYouTubeUrl(detail.mediaUrl)
                } else {
                    val track = TrackItem(
                        videoId = "web_${detail.url.hashCode()}",
                        title = activeDetailTitle,
                        channel = site.name,
                        durationSec = 0L,
                        viewsText = detail.category,
                        thumbnailUrl = detail.heroImageUrl.ifBlank { site.faviconUrl },
                        localMediaType = if (detail.mediaType == "AUDIO") DownloadMediaType.AUDIO else DownloadMediaType.VIDEO,
                        qualityBadge = if (detail.mediaType == "AUDIO") "صوت" else "فيديو",
                        directStreamUrl = detail.mediaUrl
                    )
                    onPlayDirectMedia(track)
                }
            }
        } else {
            binding.btnDetailPlayMedia.isVisible = false
        }

        // Badges (Category, Price, Rating, Duration)
        binding.detailBadgesContainer.removeAllViews()
        val badges = listOf(
            detail.priceText to true,
            detail.category to false,
            detail.ratingText to false,
            detail.durationText to false
        ).filter { it.first.isNotBlank() }
        binding.detailBadgesScroll.isVisible = badges.isNotEmpty()
        for ((label, highlighted) in badges) {
            binding.detailBadgesContainer.addView(createMetaBadge(label, highlighted))
        }

        // Meta line
        val metaLine = listOf(detail.author, detail.publishedAtText).filter { it.isNotBlank() }.joinToString(" • ")
        binding.tvDetailMeta.isVisible = metaLine.isNotBlank()
        binding.tvDetailMeta.text = metaLine

        // Readable Body Paragraphs
        binding.detailBodyContainer.removeAllViews()
        val paragraphs = detail.bodyParagraphs.ifEmpty {
            listOf("لم يتم العثور على نص مقالي مفصّل في هذه الصفحة. يمكنك تصفح الروابط الداخلية أدناه أو فتح المصدر الأصلي.")
        }
        for (p in paragraphs) {
            val tv = TextView(context).apply {
                text = p
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 14.5f
                textDirection = View.TEXT_DIRECTION_ANY_RTL
                setLineSpacing(0f, 1.35f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToPx(12) }
            }
            binding.detailBodyContainer.addView(tv)
        }

        // Gallery Images
        val extraImages = detail.galleryImages.drop(1).take(5)
        binding.detailGalleryContainer.removeAllViews()
        binding.detailGalleryScroll.isVisible = extraImages.isNotEmpty()
        for (imgUrl in extraImages) {
            val card = MaterialCardView(context).apply {
                radius = dpToPx(12).toFloat()
                cardElevation = 0f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.surface_card))
                layoutParams = LinearLayout.LayoutParams(dpToPx(180), dpToPx(120)).apply {
                    marginEnd = dpToPx(10)
                }
            }
            val iv = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            iv.load(imgUrl) {
                size(360, 240)
                scale(Scale.FILL)
                placeholder(R.drawable.bg_thumb_placeholder)
            }
            card.addView(iv)
            binding.detailGalleryContainer.addView(card)
        }

        // Related Internal Navigation Links
        binding.detailRelatedLinksContainer.removeAllViews()
        binding.detailRelatedSection.isVisible = detail.relatedLinks.isNotEmpty()
        for (rel in detail.relatedLinks) {
            val row = TextView(context).apply {
                text = "↗  ${rel.title}"
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 13.5f
                textDirection = View.TEXT_DIRECTION_ANY_RTL
                setBackgroundResource(R.drawable.bg_espresso_card)
                setPadding(dpToPx(14), dpToPx(12), dpToPx(14), dpToPx(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToPx(8) }
                setOnClickListener {
                    openDetailInternal(
                        url = rel.url,
                        fallbackTitle = rel.title,
                        pushCurrent = true,
                        forceRefresh = false
                    )
                }
            }
            binding.detailRelatedLinksContainer.addView(row)
        }
    }

    // ==================== HELPERS ====================

    private fun createCategoryChip(label: String, selected: Boolean, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12.5f
            setPadding(dpToPx(14), dpToPx(7), dpToPx(14), dpToPx(7))
            setBackgroundResource(if (selected) R.drawable.bg_pill_orange else R.drawable.bg_pill_dark)
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (selected) R.color.text_on_orange else R.color.text_primary
                )
            )
            setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dpToPx(8) }
            setOnClickListener { onClick() }
        }
    }

    private fun createMetaBadge(label: String, highlighted: Boolean): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12f
            setPadding(dpToPx(12), dpToPx(5), dpToPx(12), dpToPx(5))
            setBackgroundResource(if (highlighted) R.drawable.bg_pill_orange else R.drawable.bg_espresso_card_selected)
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (highlighted) R.color.text_on_orange else R.color.citrus_orange_light
                )
            )
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dpToPx(8) }
        }
    }

    private fun hideKeyboard(view: View) {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun dpToPx(dp: Int): Int = (dp * context.resources.displayMetrics.density).toInt()
}
