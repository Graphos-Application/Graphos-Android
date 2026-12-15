package com.example.galleryai1

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.location.Geocoder
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    companion object {
        // searchWithMobileClip()이 태깅 진행 중 화면을 갱신하는 최소 간격 — 자세한 이유는 그 함수 참고.
        private const val RESULT_RENDER_THROTTLE_MS = 250L
        private const val MENU_EXPORT_SEARCH_LOG = 1
        private const val MENU_RESUME_TAGGING = 2
        private const val DUPLICATE_SUBMIT_WINDOW_MS = 700L
        // 디버그 빌드 전용: `adb shell am start -n com.example.galleryai1/.MainActivity --es debug_search "검색어"`
        // 로 검색을 주입한다(에뮬레이터 한글 키보드 자동화가 불안정해서 — 검색 경로는 performSearch 그대로).
        // 결과는 logcat 태그 DEBUG_SEARCH_LOG_TAG로 남는다. 릴리스(디버그 불가) 빌드에선 무시된다.
        private const val EXTRA_DEBUG_SEARCH = "debug_search"
        // 디버그 빌드 전용: --es debug_dot "문장" → 문장 임베딩과 모든 사진 임베딩의 내적 상위 15개를 로그로(교차검증/임계값 확인용).
        private const val EXTRA_DEBUG_DOT = "debug_dot"
        private const val DEBUG_SEARCH_LOG_TAG = "GraphosSearch"
    }

    private val isDebuggableBuild: Boolean by lazy { (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 }
    // 사진 목록이 아직 안 불러와졌을 때 들어온 디버그 검색어(로딩 끝나면 실행).
    private var pendingDebugSearch: String? = null

    private var lastSubmittedQuery: String? = null
    private var lastSubmittedAtMs = 0L

    private lateinit var recyclerView: RecyclerView
    private var galleryAdapter: GalleryAdapter? = null
    private val galleryItems = mutableListOf<GalleryItem>()

    private lateinit var headerNormalRow: View
    private lateinit var headerSearchRow: View
    private lateinit var etSearchQuery: EditText
    private lateinit var progressSearch: ProgressBar
    private lateinit var tvNoResults: TextView

    // MediaStore 조회 + 역지오코딩(Geocoder, 네트워크 호출) + MobileCLIP 추론/Room DB 접근은
    // 메인 스레드에서 돌리면 화면이 멈추거나(ANR) Room이 예외를 던지므로 별도 스레드에서 처리한다.
    private val backgroundExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    // onCreate 직후 곧바로 첫 onResume이 따라오는데, 그건 checkGalleryPermissions()가
    // 이미 처리한 로딩과 중복이라 건너뛰기 위한 플래그.
    private var isFirstResume = true

    // 검색은 태깅·번역 등 여러 비동기 작업이 얽혀서 진행된다. 사용자가 검색을 취소하거나
    // 다른 검색어로 다시 검색하면, 이전 검색이 나중에 도착해서 화면을 엉뚱하게 덮어쓸 수 있다.
    // 검색을 새로 시작하거나 취소할 때마다 값을 올려서, 그 시점 이후 도착하는 이전 세대는
    // 화면을 건드리지 않고 조용히 무시하게 한다.
    private var searchGeneration = 0

    // ---------- 전체 사진 일괄 분석(iOS 버전의 첫 실행 라벨링 + "건너뛰기"에 대응) ----------
    // 예전엔 검색하거나 라벨 편집을 열 때만 그 자리에서 분석했는데, 그러면 첫 검색이 매번 느리고
    // 검색 전엔 아무 태그도 없다. iOS처럼 사진을 불러온 직후 미분석 사진을 백그라운드에서 일괄
    // 분석하고 진행률(n/전체)과 건너뛰기를 보여준다. iOS는 이 동안 화면을 막지만, 여기선 배너만
    // 띄워서 분석 중에도 사진을 보고 검색할 수 있게 했다.
    // TagRepository.TAGGING_VERSION이 바뀌면(태깅 모델 교체 등) 기존 사진도 전부 "미분석"이 되므로
    // 같은 경로로 자동 재분석된다.
    private lateinit var taggingBanner: View
    private lateinit var tvTaggingProgress: TextView
    private lateinit var tvPhotoCount: TextView
    private val taggingExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var taggingRunning = false
    // 사용자가 "건너뛰기"를 누르면 이번 실행 동안은 다시 시작하지 않는다(iOS와 동일 — 다음 실행 때 이어서 함).
    // 메뉴의 "사진 분석 다시 시작"으로 해제할 수 있다.
    @Volatile private var taggingSkipped = false
    @Volatile private var destroyed = false
    // 검색 중에는 검색 쪽 분석이 CPU를 먼저 쓰도록 일괄 분석을 잠시 멈춘다(backgroundExecutor가
    // 단일 스레드라 검색 작업 구간을 정확히 표시할 수 있다).
    @Volatile private var searchRunning = false

    // ---------- 하단 탭(사진 / 앨범 / 컬렉션 / 메뉴) ----------
    // 사진: 날짜별 전체 그리드(기존 화면). 앨범: 기기 폴더별. 컬렉션: AI·사용자 태그별 자동 모음.
    // 메뉴: 분석 현황/재시작, 검색 기록 내보내기, 앱 정보. 모두 같은 RecyclerView를 어댑터만 바꿔 쓰고,
    // 메뉴만 별도 ScrollView를 쓴다. 앨범/컬렉션 카드를 누르면 그 안의 사진 그리드로 들어간다(openedGroup).
    private enum class Tab { PHOTOS, ALBUMS, COLLECTIONS, MENU }
    private var currentTab = Tab.PHOTOS
    private var openedGroup: LibraryGroup? = null
    private lateinit var tabViews: Map<Tab, TextView>
    private lateinit var tvMainTitle: TextView
    private lateinit var btnHeaderBack: View
    private lateinit var btnAiSearch: View
    private lateinit var menuContainer: View
    private lateinit var menuList: LinearLayout
    private var galleryLayoutManager: GridLayoutManager? = null
    // 사진 탭을 떠났다 돌아올 때 스크롤 위치 복원용.
    private var photosScrollState: Parcelable? = null
    // 컬렉션/메뉴 집계(DB 조회)용 — 검색(backgroundExecutor)이나 일괄 분석(taggingExecutor)에 막히지 않게 분리.
    private val libraryExecutor = Executors.newSingleThreadExecutor()
    // 탭을 빠르게 바꿀 때 늦게 도착한 이전 탭의 비동기 결과가 화면을 덮어쓰지 않게 하는 토큰(searchGeneration과 같은 방식).
    private var libraryGeneration = 0

    // 1. 다중 권한 요청 (사진 접근 + 사진 위치 정보 접근)
    @RequiresApi(Build.VERSION_CODES.Q)
    private val requestPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val readImageGranted = permissions[Manifest.permission.READ_MEDIA_IMAGES] ?: false
        if (readImageGranted) {
            loadLocalPhotos()
        } else {
            Toast.makeText(this, "갤러리 접근 권한이 필요합니다.", Toast.LENGTH_SHORT).show()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 전체화면 (몰입형) 모드 적용
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        setContentView(R.layout.activity_main)
        recyclerView = findViewById(R.id.recyclerViewGallery)

        headerNormalRow = findViewById(R.id.headerNormalRow)
        headerSearchRow = findViewById(R.id.headerSearchRow)
        etSearchQuery = findViewById(R.id.etSearchQuery)
        progressSearch = findViewById(R.id.progressSearch)
        tvNoResults = findViewById(R.id.tvNoResults)
        taggingBanner = findViewById(R.id.taggingBanner)
        tvTaggingProgress = findViewById(R.id.tvTaggingProgress)
        tvPhotoCount = findViewById(R.id.tvPhotoCount)
        tvMainTitle = findViewById(R.id.tvMainTitle)
        btnHeaderBack = findViewById(R.id.btnHeaderBack)
        btnAiSearch = findViewById(R.id.btnAiSearch)
        menuContainer = findViewById(R.id.menuContainer)
        menuList = findViewById(R.id.menuList)
        setupSearchUi()
        setupMainMenu()
        setupTabs()
        findViewById<View>(R.id.btnSkipTagging).setOnClickListener {
            taggingSkipped = true
            taggingBanner.visibility = View.GONE
        }

        pendingDebugSearch = debugSearchQuery(intent)
        checkGalleryPermissions()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isDebuggableBuild) intent.getStringExtra(EXTRA_DEBUG_DOT)?.let { text ->
            backgroundExecutor.execute {
                val top = TagRepository.rankByText(this, text).take(15)
                android.util.Log.d(DEBUG_SEARCH_LOG_TAG, "dot text='$text' top=${top.map { "${Uri.parse(it.first).lastPathSegment}:${"%.4f".format(it.second)}" }}")
            }
        }
        val query = debugSearchQuery(intent) ?: return
        if (currentPhotos().isEmpty()) pendingDebugSearch = query else runDebugSearch(query)
    }

    private fun debugSearchQuery(intent: Intent?): String? =
        if (isDebuggableBuild) intent?.getStringExtra(EXTRA_DEBUG_SEARCH)?.takeIf { it.isNotBlank() } else null

    private fun runDebugSearch(query: String) {
        if (currentTab != Tab.PHOTOS) selectTab(Tab.PHOTOS)
        enterSearchMode()
        etSearchQuery.setText(query)
        performSearch(query)
    }

    // 상단 ⋯ 버튼(예전엔 아무 동작도 연결 안 된 상태였음).
    private fun setupMainMenu() {
        val btn = findViewById<View>(R.id.btnMainMenu)
        btn.setOnClickListener {
            val popup = PopupMenu(this, btn)
            popup.menu.add(0, MENU_EXPORT_SEARCH_LOG, 0, "검색 기록 내보내기 (CSV)")
            if (taggingSkipped) popup.menu.add(0, MENU_RESUME_TAGGING, 1, "사진 분석 다시 시작")
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_EXPORT_SEARCH_LOG -> {
                        exportSearchLogs()
                        true
                    }
                    MENU_RESUME_TAGGING -> {
                        taggingSkipped = false
                        startBackgroundTagging(galleryItems.filterIsInstance<GalleryItem.Photo>())
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }
    }

    // iOS 버전의 SearchLogManager.exportSearchLogsAsCSV()와 같은 형식의 CSV를 다운로드 폴더에 저장.
    private fun exportSearchLogs() {
        SearchLogManager.exportCsv(this) { location, count ->
            val msg = when {
                location == null -> "검색 기록을 내보내지 못했어요."
                count == 0 -> "아직 검색 기록이 없어요. (빈 파일 저장: $location)"
                else -> "검색 기록 ${count}건을 저장했어요: $location"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun updatePhotoCount() {
        if (currentTab != Tab.PHOTOS) return
        val count = galleryItems.count { it is GalleryItem.Photo }
        tvPhotoCount.text = "사진 ${count}장"
    }

    // ---------- 하단 탭 ----------

    private fun setupTabs() {
        tabViews = mapOf(
            Tab.PHOTOS to findViewById(R.id.tabPhotos),
            Tab.ALBUMS to findViewById(R.id.tabAlbums),
            Tab.COLLECTIONS to findViewById(R.id.tabCollections),
            Tab.MENU to findViewById(R.id.tabMenu)
        )
        tabViews.forEach { (tab, view) -> view.setOnClickListener { selectTab(tab) } }
        btnHeaderBack.setOnClickListener { closeGroup() }
        styleTabs()

        // 뒤로가기: 검색 중이면 검색 종료 → 앨범/컬렉션 안이면 목록으로 → 사진 외 탭이면 사진 탭으로 → 그 외엔 기본 동작(앱 종료).
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    headerSearchRow.visibility == View.VISIBLE -> exitSearchMode()
                    openedGroup != null -> closeGroup()
                    currentTab != Tab.PHOTOS -> selectTab(Tab.PHOTOS)
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    private fun styleTabs() {
        tabViews.forEach { (tab, view) ->
            val selected = tab == currentTab
            view.setBackgroundColor(if (selected) 0xFF48484A.toInt() else 0x00000000)
            view.setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xFF8E8E93.toInt())
            view.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
    }

    private fun selectTab(tab: Tab) {
        if (headerSearchRow.visibility == View.VISIBLE) exitSearchMode()
        if (currentTab == Tab.PHOTOS && openedGroup == null && recyclerView.adapter === galleryAdapter) {
            photosScrollState = recyclerView.layoutManager?.onSaveInstanceState()
        }
        if (tab == currentTab && openedGroup == null) {
            // 이미 보고 있는 탭을 다시 누르면 맨 위로(일반적인 탭바 동작).
            recyclerView.scrollToPosition(0)
            return
        }
        currentTab = tab
        openedGroup = null
        styleTabs()
        renderCurrentTab()
    }

    private fun openGroup(group: LibraryGroup) {
        openedGroup = group
        renderCurrentTab()
    }

    private fun closeGroup() {
        openedGroup = null
        renderCurrentTab()
    }

    /** 현재 탭(+ 열린 앨범/컬렉션) 상태대로 헤더와 본문을 다시 그린다. */
    private fun renderCurrentTab() {
        val myGeneration = ++libraryGeneration
        tvNoResults.visibility = View.GONE
        val group = openedGroup
        btnHeaderBack.visibility = if (group != null) View.VISIBLE else View.GONE
        // 검색은 전체 사진 대상이라 사진 탭 첫 화면에서만 노출한다.
        btnAiSearch.visibility = if (currentTab == Tab.PHOTOS && group == null) View.VISIBLE else View.GONE
        menuContainer.visibility = if (currentTab == Tab.MENU) View.VISIBLE else View.GONE
        recyclerView.visibility = if (currentTab == Tab.MENU) View.GONE else View.VISIBLE

        if (group != null) {
            renderGroupPhotos(group)
            return
        }
        when (currentTab) {
            Tab.PHOTOS -> {
                tvMainTitle.text = "보관함"
                updatePhotoCount()
                val adapter = galleryAdapter
                val lm = galleryLayoutManager
                if (adapter != null && lm != null) {
                    recyclerView.layoutManager = lm
                    recyclerView.adapter = adapter
                    photosScrollState?.let { lm.onRestoreInstanceState(it) }
                }
            }
            Tab.ALBUMS -> {
                tvMainTitle.text = "앨범"
                val albums = buildAlbums(currentPhotos())
                tvPhotoCount.text = "앨범 ${(albums.size - 1).coerceAtLeast(0)}개"
                showGroupGrid(albums, "사진이 없어요.")
            }
            Tab.COLLECTIONS -> {
                tvMainTitle.text = "컬렉션"
                tvPhotoCount.text = "AI가 태그별로 모은 사진"
                showGroupGrid(emptyList(), null)
                val existing = currentPhotos().map { it.uri.toString() }.toSet()
                libraryExecutor.execute {
                    val collections = TagRepository.loadCollections(this, existing)
                    mainHandler.post {
                        if (myGeneration != libraryGeneration || destroyed) return@post
                        tvPhotoCount.text = "AI가 태그별로 모은 사진 · ${collections.size}개"
                        showGroupGrid(
                            collections,
                            if (taggingRunning) "사진을 분석하고 있어요. 분석이 끝나면 태그별로 모아 보여드려요."
                            else "아직 모을 만한 태그가 없어요. 사진이 분석되면 태그별로 모아 보여드려요."
                        )
                    }
                }
            }
            Tab.MENU -> {
                tvMainTitle.text = "메뉴"
                tvPhotoCount.text = ""
                renderMenuTab(myGeneration)
            }
        }
    }

    private fun currentPhotos(): List<GalleryItem.Photo> = galleryItems.filterIsInstance<GalleryItem.Photo>()

    private fun showGroupGrid(groups: List<LibraryGroup>, emptyMessage: String?) {
        recyclerView.layoutManager = GridLayoutManager(this, 2)
        recyclerView.adapter = LibraryGroupAdapter(groups) { openGroup(it) }
        if (groups.isEmpty() && emptyMessage != null) {
            tvNoResults.text = emptyMessage
            tvNoResults.visibility = View.VISIBLE
        }
    }

    // 앨범/컬렉션 안의 사진 그리드 — 사진 탭과 같은 GalleryAdapter라 탭하면 상세보기, 길게 누르면 라벨 편집이 그대로 된다.
    private fun renderGroupPhotos(group: LibraryGroup) {
        val byUri = currentPhotos().associateBy { it.uri.toString() }
        val photos = group.photoUris.mapNotNull { byUri[it] }
        tvMainTitle.text = group.title
        tvPhotoCount.text = "사진 ${photos.size}장"
        recyclerView.layoutManager = GridLayoutManager(this, 4)
        recyclerView.adapter = GalleryAdapter(photos)
        if (photos.isEmpty()) {
            tvNoResults.text = "사진이 없어요."
            tvNoResults.visibility = View.VISIBLE
        }
    }

    // "메뉴" 탭: 숫자(분석 현황, 검색 기록 수)는 DB 조회라 먼저 "…"로 그리고 비동기로 채운다.
    private fun renderMenuTab(generation: Int) {
        val photoUris = currentPhotos().map { it.uri.toString() }
        fun draw(analyzed: Int?, logCount: Int?) {
            menuList.removeAllViews()
            addMenuSection("AI 분석")
            val status = when {
                taggingRunning -> " · 분석 진행 중"
                taggingSkipped -> " · 건너뜀"
                else -> ""
            }
            addMenuRow("분석 현황", "분석 완료 ${analyzed ?: "…"} / 전체 ${photoUris.size}장$status", null)
            addMenuRow("사진 분석 다시 시작", "건너뛴 분석을 이어서 하거나 새로 추가된 사진을 분석해요") {
                taggingSkipped = false
                if (taggingRunning) {
                    Toast.makeText(this, "이미 분석 중이에요.", Toast.LENGTH_SHORT).show()
                } else {
                    startBackgroundTagging(currentPhotos())
                    Toast.makeText(this, "분석할 사진이 있으면 상단에 진행 상황이 표시돼요.", Toast.LENGTH_SHORT).show()
                }
                mainHandler.postDelayed({ if (currentTab == Tab.MENU) renderCurrentTab() }, 500)
            }
            addMenuSection("검색 기록")
            addMenuRow("검색 기록 내보내기 (CSV)", "저장된 검색 ${logCount ?: "…"}건 · 다운로드 폴더에 저장해요") { exportSearchLogs() }
            addMenuSection("정보")
            val version = try {
                packageManager.getPackageInfo(packageName, 0).versionName ?: ""
            } catch (_: Exception) {
                ""
            }
            addMenuRow("Graphos $version", "사진 분석과 검색은 모두 기기 안에서만 이뤄지고, 사진은 외부로 전송되지 않아요.", null)
        }
        draw(null, null)
        libraryExecutor.execute {
            val analyzed = TagRepository.countAnalyzed(this, photoUris)
            val logCount = AppDatabase.getInstance(this).searchLogDao().count()
            mainHandler.post {
                if (generation != libraryGeneration || destroyed || currentTab != Tab.MENU) return@post
                draw(analyzed, logCount)
            }
        }
    }

    private fun addMenuSection(title: String) {
        val tv = TextView(this).apply {
            text = title
            setTextColor(0xFF8E8E93.toInt())
            textSize = 13f
            setPadding(8, (20 * resources.displayMetrics.density).toInt(), 0, 0)
        }
        menuList.addView(tv)
    }

    private fun addMenuRow(title: String, subtitle: String?, onClick: (() -> Unit)?) {
        val row = layoutInflater.inflate(R.layout.item_menu_row, menuList, false)
        row.findViewById<TextView>(R.id.tvMenuTitle).apply {
            text = title
            if (onClick != null) setTextColor(0xFF0A84FF.toInt())
        }
        if (subtitle != null) {
            row.findViewById<TextView>(R.id.tvMenuSubtitle).apply {
                text = subtitle
                visibility = View.VISIBLE
            }
        }
        if (onClick != null) row.setOnClickListener { onClick() }
        menuList.addView(row)
    }

    /**
     * 아직 분석 안 된 사진을 백그라운드에서 하나씩 분석하며 배너로 진행률을 보여준다.
     * 이미 돌고 있거나 사용자가 건너뛰었으면 아무것도 안 한다.
     */
    private fun startBackgroundTagging(photos: List<GalleryItem.Photo>) {
        if (taggingRunning || taggingSkipped || destroyed || photos.isEmpty()) return
        taggingRunning = true
        taggingExecutor.execute {
            try {
                val pending = photos.map { it.uri.toString() }.filterNot { TagRepository.isAnalyzed(this, it) }
                if (pending.isEmpty()) return@execute
                val total = pending.size
                mainHandler.post { showTaggingProgress(0, total) }
                for ((index, uri) in pending.withIndex()) {
                    while (searchRunning && !taggingSkipped && !destroyed) Thread.sleep(150)
                    if (taggingSkipped || destroyed) break
                    // 검색/라벨 편집 쪽에서 그사이 이미 분석했을 수 있다(analyzePhotoBlocking 안에서도 재확인함).
                    try {
                        TagRepository.analyzePhotoBlocking(this, uri)
                    } catch (e: Exception) {
                        // 사진 한 장 실패(디코딩/추론 오류)로 전체 일괄 분석이나 앱이 죽지 않게 넘어간다.
                        android.util.Log.w("GalleryAI", "background tagging failed: $uri", e)
                    }
                    val done = index + 1
                    mainHandler.post { showTaggingProgress(done, total) }
                }
            } catch (_: InterruptedException) {
                // 액티비티 종료로 executor가 중단됨
            } finally {
                taggingRunning = false
                mainHandler.post {
                    if (destroyed) return@post
                    taggingBanner.visibility = View.GONE
                    // 분석 결과가 바뀌었으니 컬렉션/메뉴(분석 현황)를 보고 있으면 새로 그린다.
                    if ((currentTab == Tab.COLLECTIONS && openedGroup == null) || currentTab == Tab.MENU) renderCurrentTab()
                }
            }
        }
    }

    private fun showTaggingProgress(done: Int, total: Int) {
        if (destroyed || taggingSkipped) return
        tvTaggingProgress.text = "사진 AI 분석 중... ($done/$total)"
        taggingBanner.visibility = if (done < total) View.VISIBLE else View.GONE
    }

    private fun setupSearchUi() {
        findViewById<View>(R.id.btnAiSearch).setOnClickListener { enterSearchMode() }
        findViewById<View>(R.id.btnCloseSearch).setOnClickListener { exitSearchMode() }

        etSearchQuery.setOnEditorActionListener { _, actionId, event ->
            val isSearchAction = actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isSearchAction) {
                // Enter 한 번에 IME 검색 액션과 하드웨어 Enter 키 이벤트가 둘 다 들어오는 경우가 있다
                // (에뮬레이터에서 검색 기록이 0.15초 간격으로 2건씩 쌓이는 걸 확인). 같은 검색어가
                // 짧은 간격으로 다시 들어오면 한 번만 처리한다.
                val query = etSearchQuery.text.toString()
                val now = SystemClock.elapsedRealtime()
                if (!(query == lastSubmittedQuery && now - lastSubmittedAtMs < DUPLICATE_SUBMIT_WINDOW_MS)) {
                    lastSubmittedQuery = query
                    lastSubmittedAtMs = now
                    performSearch(query)
                }
                true
            } else {
                false
            }
        }
    }

    private fun enterSearchMode() {
        // 검색어를 치는 동안 텍스트 인코더를 미리 올려 첫 벡터 검색 지연(약 3초)을 숨긴다.
        GraphosEngine.warmUpText(this)
        headerNormalRow.visibility = View.GONE
        headerSearchRow.visibility = View.VISIBLE
        etSearchQuery.setText("")
        // 앨범/컬렉션 빈 화면 안내로 바뀌었을 수 있는 문구를 검색용으로 되돌린다.
        tvNoResults.text = "검색 결과가 없어요"
        etSearchQuery.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(etSearchQuery, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun exitSearchMode() {
        // 진행 중이던 검색을 낡은 세대로 만든다 — 뒤늦게 도착하는 그 검색의 콜백들이 아래에서
        // 다시 보여주는 전체 목록을 덮어쓰지 못하게 막는다.
        searchGeneration++
        headerSearchRow.visibility = View.GONE
        headerNormalRow.visibility = View.VISIBLE
        etSearchQuery.setText("")
        progressSearch.visibility = View.GONE
        tvNoResults.visibility = View.GONE

        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(etSearchQuery.windowToken, 0)

        galleryAdapter?.updateItems(galleryItems)
        recyclerView.scrollToPosition(0)
    }

    // MobileCLIP 태그(자동 태깅 + 사용자 태그)로 사진을 찾는다. 한글 검색어 <-> 영어 태그가 서로
    // 매칭되도록 SearchSynonyms/TranslationTagger로 검색어를 확장한다. 아직 태깅 전인 사진은
    // 검색 시점에 바로 분석부터 마치고 결과에 반영한다.
    private fun performSearch(rawQuery: String) {
        // 이 검색을 새 세대로 등록한다 — 이전 검색에서 아직 안 끝난 작업이 있다면 이제 전부
        // 낡은 세대가 되어, 화면에 도달해도 무시된다.
        val myGeneration = ++searchGeneration

        if (rawQuery.trim().isEmpty()) {
            tvNoResults.visibility = View.GONE
            galleryAdapter?.updateItems(galleryItems)
            return
        }

        // iOS 버전과 동일하게, 결과가 있든 없든 사용자가 실제로 제출한 검색어를 기록한다.
        SearchLogManager.save(this, rawQuery)

        var allPhotos = galleryItems.filterIsInstance<GalleryItem.Photo>()
        if (allPhotos.isEmpty()) {
            tvNoResults.visibility = View.VISIBLE
            galleryAdapter?.updateItems(emptyList())
            return
        }

        // "재작년에", "지난 여름정도에" 같은 시간 표현을 먼저 걷어내서 날짜 범위로 거른다.
        // 남는 텍스트("아들과 식당에서")만 태그 매칭에 넘긴다 — 그대로 두면 "여름" 같은 단어가
        // 태그 매칭에도 필수 조건으로 끼어들어서 결과가 항상 0건이 되어버린다.
        val (dateRange, remainingQuery) = DateExpressionParser.parse(rawQuery)
        // "강아지 빼고 바다 사진", "사람 없는 사진" 같은 부정 표현을 걷어내서 제외 조건으로 따로 둔다
        // (iOS 버전의 includedLabels/excludedLabels에 대응). 부정 표현이 없으면 원문 그대로.
        val exclusion = splitExclusionQuery(remainingQuery)
        val includeText = exclusion.includeText
        if (dateRange != null) {
            allPhotos = allPhotos.filter { it.dateTakenMillis in dateRange }
            if (allPhotos.isEmpty()) {
                tvNoResults.visibility = View.VISIBLE
                galleryAdapter?.updateItems(emptyList())
                return
            }
            // "2024년 사진 찾아줘"처럼 날짜 표현을 걷어내고 남은 텍스트가 "사진"/"찾아줘" 같은
            // 불용어뿐이면(실제 찾을 대상이 없으면) 그 텍스트를 태그 조건으로 취급하지 않는다.
            if (!SearchSynonyms.hasMeaningfulContent(includeText) && exclusion.excludedTerms.isEmpty()) {
                tvNoResults.visibility = View.GONE
                galleryAdapter?.updateItems(allPhotos)
                recyclerView.scrollToPosition(0)
                return
            }
        }

        tvNoResults.visibility = View.GONE
        progressSearch.visibility = View.VISIBLE

        // "사람 없는 사진"처럼 제외 조건만 있으면 포함 조건 번역은 건너뛴다(전체에서 빼기만 하면 됨).
        if (exclusion.excludedTerms.isNotEmpty() && !SearchSynonyms.hasMeaningfulContent(includeText)) {
            searchWithMobileClip(includeText, exclusion.excludedTerms, allPhotos, null, myGeneration)
            return
        }

        // 번역 기반 동의어 확장(모든 기기에서 동작)을 먼저 시도하고, 안 되면(모델 다운로드 전 등)
        // searchWithMobileClip 안에서 SearchSynonyms 사전 기반으로 대체한다 — "되면 보강, 안 되면
        // 조용히 기존 방식" 원칙은 그대로 유지.
        TranslationTagger.expandToConceptGroups(this, includeText) { translationConceptGroups ->
            if (myGeneration != searchGeneration) return@expandToConceptGroups
            searchWithMobileClip(includeText, exclusion.excludedTerms, allPhotos, translationConceptGroups, myGeneration)
        }
    }

    // Tier1(태그 인덱스 매칭)을 우선 시도하고, 걸리는 게 하나도 없으면 Tier2(MobileCLIP 벡터 유사도
    // 폴백)로 넘어간다 — setting.md 검색 파이프라인 4.2절. 사진이 많으면 이미 태깅된 사진부터
    // 먼저 보여주고 나머지는 태깅이 끝나는 대로 결과를 갱신한다.
    private fun searchWithMobileClip(
        includeText: String,
        excludedTerms: List<String>,
        allPhotos: List<GalleryItem.Photo>,
        translationConceptGroups: List<Set<String>>?,
        generation: Int
    ) {
        backgroundExecutor.execute {
            searchRunning = true
            try {
                runSearch(includeText, excludedTerms, allPhotos, translationConceptGroups, generation)
            } finally {
                searchRunning = false
            }
        }
    }

    // backgroundExecutor 스레드에서만 호출된다.
    private fun runSearch(
        includeText: String,
        excludedTerms: List<String>,
        allPhotos: List<GalleryItem.Photo>,
        translationConceptGroups: List<Set<String>>?,
        generation: Int
    ) {
        TagRepository.registerPhotos(this, allPhotos)
        if (generation != searchGeneration) return

        // 제외 조건만 있는 검색("사람 없는 사진"): 포함 조건 없이 "전체 - 제외"로 계산한다.
        val includeAll = excludedTerms.isNotEmpty() && !SearchSynonyms.hasMeaningfulContent(includeText)
        val conceptGroups = if (includeAll) emptyList() else translationConceptGroups ?: SearchSynonyms.expandGrouped(includeText)
        if (conceptGroups.isEmpty() && !includeAll) {
            mainHandler.post {
                if (generation != searchGeneration) return@post
                progressSearch.visibility = View.GONE
                tvNoResults.visibility = if (allPhotos.isEmpty()) View.VISIBLE else View.GONE
                galleryAdapter?.updateItems(allPhotos)
                recyclerView.scrollToPosition(0)
            }
            return
        }

        // 제외 대상 단어마다 원형/조사 뗀 형태/사전 대응어 + 번역(되면)까지 후보로 모은다 — 하나라도 걸리면 뺀다.
        val excludedTagTerms = excludedTerms.flatMap { term ->
            val translated = TranslationTagger.translateToEnglishBlocking(this, term)?.trim()?.lowercase(Locale.ROOT)
            SearchSynonyms.expandExcludedTerm(term) + listOfNotNull(translated?.takeIf { it.isNotEmpty() })
        }.toSet()

        val allUris = allPhotos.map { it.uri.toString() }
        val pendingUris = allUris.filterNot { TagRepository.isAnalyzed(this, it) }
        // "전체 - 제외" 검색에서 아직 분석 안 된 사진은 제외 대상인지 모르므로, 분석이 끝난 사진만 보여준다.
        val analyzedUris = (allUris - pendingUris.toSet()).toMutableSet()

        fun renderResults(stillWorking: Boolean) {
            if (generation != searchGeneration) return
            var usedTier2 = false
            // Tier2 결과는 유사도 순서(가장 비슷한 사진이 먼저)를 유지한다. Tier1(태그)/제외 전용 검색은 기존처럼 날짜순.
            var tier2Ranking: List<String>? = null
            val excludedUris = TagRepository.findUrisMatchingAnyTerm(this, excludedTagTerms)
            val baseUris: Set<String> = if (includeAll) {
                analyzedUris.toSet()
            } else {
                val tier1 = TagRepository.findMatchingUris(this, conceptGroups)
                // Tier1에서 제외 대상을 빼고 남는 게 없을 때만 Tier2로 넘어간다(needsVectorFallback 참고 —
                // 태깅 중이면 미룸). Tier2 모델도 부정문을 이해 못 하므로 제외 표현을 걷어낸 includeText로만
                // 돌리고, 제외 대상은 결과에서 뺀다(컷오프 기준점은 제외 전 전체 최고점 — selectVectorResults 참고).
                if (!needsVectorFallback(tier1, excludedUris, stillWorking)) tier1 else {
                    usedTier2 = true
                    TagRepository.vectorSearch(this, includeText, excludedUris).also { tier2Ranking = it }.toSet()
                }
            }
            val finalUris = baseUris - excludedUris
            val results = tier2Ranking?.let { ranked ->
                val byUri = allPhotos.associateBy { it.uri.toString() }
                ranked.filter { it in finalUris }.mapNotNull { byUri[it] }
            } ?: allPhotos.filter { finalUris.contains(it.uri.toString()) }
            if (!stillWorking && isDebuggableBuild) {
                android.util.Log.d(
                    DEBUG_SEARCH_LOG_TAG,
                    "include='$includeText' excluded=$excludedTerms excludedTagTerms=$excludedTagTerms " +
                        "includeAll=$includeAll tier2=$usedTier2 groups=$conceptGroups base=${baseUris.size} removed=${(baseUris intersect excludedUris).size} " +
                        "count=${results.size} ids=${results.map { it.uri.lastPathSegment }}"
                )
            }
            mainHandler.post {
                if (generation != searchGeneration) return@post
                galleryAdapter?.updateItems(results)
                if (!stillWorking) {
                    progressSearch.visibility = View.GONE
                    tvNoResults.visibility = if (results.isEmpty()) View.VISIBLE else View.GONE
                    recyclerView.scrollToPosition(0)
                }
            }
        }

        // renderResults()는 매번 Tier1 DB 조회(+ 필요시 전체 사진 스캔하는 Tier2)를 다시 돌리므로,
        // 태깅 안 된 사진이 많을 때(수백 장) 사진 한 장 끝날 때마다 매번 부르면 그만큼 불필요한
        // DB 왕복이 쌓여 전체 검색이 오히려 느려진다. 일정 간격으로만 갱신하고, 처음(즉시 응답
        // 체감용)과 마지막(최종 결과 확정)은 항상 갱신한다.
        var lastRenderElapsedMs = 0L
        renderResults(stillWorking = pendingUris.isNotEmpty())
        for ((index, uri) in pendingUris.withIndex()) {
            if (generation != searchGeneration) return
            TagRepository.analyzePhotoBlocking(this, uri)
            analyzedUris.add(uri)
            val isLast = index == pendingUris.lastIndex
            val now = SystemClock.elapsedRealtime()
            if (shouldRenderSearchProgress(isLast, now, lastRenderElapsedMs, RESULT_RENDER_THROTTLE_MS)) {
                lastRenderElapsedMs = now
                renderResults(stillWorking = !isLast)
            }
        }
    }

    private fun hasGalleryPermission(): Boolean {
        val permissions = arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.ACCESS_MEDIA_LOCATION
        )
        return permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun checkGalleryPermissions() {
        if (hasGalleryPermission()) {
            loadLocalPhotos()
        } else {
            requestPermissionsLauncher.launch(
                arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.ACCESS_MEDIA_LOCATION)
            )
        }
    }

    // 2. 사진의 실제 위치 정보를 가져와 주소(시/구)로 변환하는 함수
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun getLocationName(uri: Uri): String {
        try {
            // 안드로이드 10 이상: 위치 정보가 포함된 원본 사진을 시스템에 요청
            val originalUri = MediaStore.setRequireOriginal(uri)
            contentResolver.openInputStream(originalUri)?.use { stream ->
                val exif = ExifInterface(stream)

                // --- 에러가 났던 부분 수정 ---
                val latLong = FloatArray(2) // 값을 담을 빈 배열 생성
                if (exif.getLatLong(latLong)) { // 위치 정보가 있으면 배열에 값을 채우고 true 반환
                    val lat = latLong[0].toDouble()
                    val lng = latLong[1].toDouble()

                    val geocoder = Geocoder(this, Locale.KOREAN)

                    // 위도/경도를 주소로 변환
                    val addresses = geocoder.getFromLocation(lat, lng, 1)
                    if (!addresses.isNullOrEmpty()) {
                        val address = addresses[0]
                        // locality(시), subLocality(구), adminArea(도) 중 있는 것을 반환
                        return address.locality ?: address.subLocality ?: address.adminArea ?: "위치 정보 없음"
                    }
                }
                // -----------------------------
            }
        } catch (e: Exception) {
            // 위치 정보가 아예 없는 사진이거나, 권한이 거부된 경우 무시
        }
        return "기기 저장 사진" // 기본값
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun loadLocalPhotos() {
        backgroundExecutor.execute {
            val items = queryPhotosWithHeaders()
            mainHandler.post {
                galleryItems.clear()
                galleryItems.addAll(items)
                setupRecyclerView()
                updatePhotoCount()
                pendingDebugSearch?.let { pendingDebugSearch = null; runDebugSearch(it) }
            }

            // 지금 사진첩에 실제로 존재하는 사진을 Room에 등록하고, 삭제된 사진의 태깅 데이터를 정리한다.
            val photos = items.filterIsInstance<GalleryItem.Photo>()
            TagRepository.registerPhotos(this, photos)
            TagRepository.pruneDeleted(this, photos.map { it.uri.toString() }.toSet())
            // 등록이 끝난 뒤에 일괄 분석을 시작한다(분석 결과 저장 시 PhotoAlbum 행이 먼저 있어야 함).
            mainHandler.post { startBackgroundTagging(photos) }
        }
    }

    // MediaStore 커서 순회 + 날짜별 역지오코딩을 백그라운드 스레드에서 수행하고 결과 리스트만 반환한다.
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryPhotosWithHeaders(): List<GalleryItem> {
        val result = mutableListOf<GalleryItem>()
        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_TAKEN} DESC"

        contentResolver.query(uri, projection, null, null, sortOrder)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val bucketIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_ID)
            val bucketNameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)

            val dateFormat = SimpleDateFormat("M월 d일", Locale.KOREAN)
            var lastDate = ""

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val dateTaken = cursor.getLong(dateColumn)
                val contentUri: Uri = ContentUris.withAppendedId(uri, id)

                val photoDate = dateFormat.format(Date(dateTaken))

                // 날짜가 바뀔 때마다 해당 일자의 첫 번째 사진 위치를 읽어옵니다.
                if (photoDate != lastDate) {
                    lastDate = photoDate
                    val locationName = getLocationName(contentUri)
                    result.add(GalleryItem.Header(photoDate, locationName))
                }

                result.add(
                    GalleryItem.Photo(
                        contentUri,
                        dateTaken,
                        cursor.getLong(bucketIdColumn),
                        cursor.getString(bucketNameColumn) ?: ""
                    )
                )
            }
        }
        return result
    }

    private fun setupRecyclerView() {
        val adapter = GalleryAdapter(galleryItems)
        galleryAdapter = adapter
        val gridLayoutManager = GridLayoutManager(this, 4)
        galleryLayoutManager = gridLayoutManager

        gridLayoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                return if (adapter.getItemViewType(position) == 0) 4 else 1
            }
        }

        // 사진을 다 불러오기 전에 다른 탭으로 옮겼으면 그 탭 화면을 덮어쓰지 않는다(돌아오면 renderCurrentTab이 붙인다).
        if (currentTab == Tab.PHOTOS && openedGroup == null) {
            recyclerView.layoutManager = gridLayoutManager
            recyclerView.adapter = adapter
        }
    }

    // 기획서 "1-A) 어플을 키거나 ... 추가 및 삭제된 사진에 대해 태깅작업 실시"에 대응:
    // 앱을 백그라운드로 보낸 사이(다른 갤러리 앱 등에서) 사진이 삭제됐을 수도 있으므로,
    // 다시 포그라운드로 돌아올 때마다 사진첩을 재조회해서 추가/삭제를 다시 반영한다.
    // (onCreate 직후 첫 onResume은 checkGalleryPermissions()가 이미 로딩했으니 건너뜀)
    //
    // 주의: 상세보기(DetailActivity)에서 뒤로 나올 때도 onResume이 매번 불린다. 처음엔
    // loadLocalPhotos()(= setupRecyclerView() 재호출)를 그대로 썼는데, 그러면 매번 새
    // GridLayoutManager가 만들어져서 스크롤이 맨 위로 튀고, 마침 검색 결과를 보고 있던 중이면
    // 그 위에 전체 사진 목록으로 어댑터가 통째로 교체돼버려서 검색 결과가 사라지거나 뒤죽박죽되는
    // 회귀 버그가 있었다. 그래서 여기서는 setupRecyclerView()를 다시 부르지 않고, ① 태깅 데이터
    // 정리는 항상 조용히 하되 ② 화면 갱신은 검색 중이 아닐 때만, 그것도 DiffUtil 기반
    // updateItems()로 스크롤 위치를 유지한 채 반영한다.
    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onResume() {
        super.onResume()
        if (isFirstResume) {
            isFirstResume = false
            return
        }
        if (!hasGalleryPermission()) return

        backgroundExecutor.execute {
            val items = queryPhotosWithHeaders()
            val photos = items.filterIsInstance<GalleryItem.Photo>()
            TagRepository.registerPhotos(this, photos)
            TagRepository.pruneDeleted(this, photos.map { it.uri.toString() }.toSet())

            mainHandler.post {
                // 검색 결과를 보여주는 중이면 건드리지 않는다 — 위 설명대로 여기서 화면을
                // 갈아치우면 진행 중이거나 방금 끝난 검색 결과와 충돌한다.
                if (headerSearchRow.visibility != View.VISIBLE) {
                    val changed = galleryItems != items
                    galleryItems.clear()
                    galleryItems.addAll(items)
                    if (galleryAdapter != null) {
                        galleryAdapter?.updateItems(galleryItems)
                    } else {
                        setupRecyclerView()
                    }
                    updatePhotoCount()
                    // 앨범/컬렉션/메뉴를 보고 있었고 사진첩이 실제로 바뀌었을 때만 다시 그린다 — 상세보기에서
                    // 돌아올 때마다 다시 그리면 열려 있던 앨범의 스크롤이 맨 위로 튄다. (열린 앨범/컬렉션은
                    // renderGroupPhotos가 지금 있는 사진만 골라 그리므로 삭제된 사진은 자연히 빠진다.)
                    if (changed && (currentTab != Tab.PHOTOS || openedGroup != null)) renderCurrentTab()
                }
                // 백그라운드에 있는 사이 새로 찍거나 받은 사진이 있으면 이어서 분석한다.
                startBackgroundTagging(photos)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        destroyed = true
        backgroundExecutor.shutdown()
        taggingExecutor.shutdownNow()
        libraryExecutor.shutdown()
    }
}

/**
 * [MainActivity.searchWithMobileClip]가 태깅 진행 중 화면을 얼마나 자주 갱신할지 결정하는 순수 로직.
 * 마지막 사진이거나 마지막 갱신 이후 [throttleMs]가 지났으면 갱신한다 — 그 외엔 건너뛰어서, 사진이
 * 많을 때 사진 한 장 끝날 때마다 Tier1 DB 재조회가 쌓이는 걸 막는다.
 */
internal fun shouldRenderSearchProgress(isLast: Boolean, nowMs: Long, lastRenderMs: Long, throttleMs: Long): Boolean =
    isLast || nowMs - lastRenderMs >= throttleMs
