package com.example.galleryai1

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.viewpager2.widget.ViewPager2
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DetailActivity : ComponentActivity() {
    // ---------- 아래로 끌어서 닫기(iOS 상세 화면의 dismissGesture에 대응) ----------
    // ViewPager2(좌우 넘김)·PhotoView(핀치 줌/이동)와 제스처가 겹치므로 dispatchTouchEvent에서 먼저
    // 가로채 판단한다: 손가락 하나, 확대 안 된 상태, 세로 이동이 가로보다 확실히 클 때만 "닫기 드래그"로
    // 보고, 그 순간 하위 뷰에는 CANCEL을 보내 좌우 넘김/이동이 같이 일어나지 않게 한다.
    private var viewPager: ViewPager2? = null
    private var overlayButtons: List<View> = emptyList()
    private var touchSlop = 0
    private var dismissThresholdPx = 0f
    private var downX = 0f
    private var downY = 0f
    private var isDismissDragging = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val pager = viewPager ?: return super.dispatchTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                isDismissDragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (!isDismissDragging && ev.pointerCount == 1 && !isCurrentPhotoZoomed() &&
                    abs(dy) > touchSlop * 2 && abs(dy) > abs(dx) * 1.5f
                ) {
                    isDismissDragging = true
                    val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                }
                if (isDismissDragging) {
                    applyDismissProgress(pager, dy)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDismissDragging) {
                    isDismissDragging = false
                    val dy = ev.rawY - downY
                    if (ev.actionMasked == MotionEvent.ACTION_UP && abs(dy) > dismissThresholdPx) {
                        finish()
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, android.R.anim.fade_out)
                    } else {
                        pager.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(200).start()
                        overlayButtons.forEach { it.animate().alpha(1f).setDuration(200).start() }
                    }
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun applyDismissProgress(pager: ViewPager2, dy: Float) {
        val progress = (abs(dy) / (dismissThresholdPx * 3)).coerceIn(0f, 1f)
        pager.translationY = dy
        pager.scaleX = 1f - progress * 0.15f
        pager.scaleY = 1f - progress * 0.15f
        overlayButtons.forEach { it.alpha = 1f - progress }
    }

    // 확대된 상태에서 세로로 끌면 사진 이동이어야 하므로 닫기 제스처를 시작하지 않는다.
    private fun isCurrentPhotoZoomed(): Boolean {
        val pager = viewPager ?: return false
        val rv = pager.getChildAt(0) as? RecyclerView ?: return false
        val holder = rv.findViewHolderForAdapterPosition(pager.currentItem) as? DetailPagerAdapter.PhotoViewHolder
            ?: return false
        return holder.photoView.scale > 1.01f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        setContentView(R.layout.activity_detail)

        val viewPager = findViewById<ViewPager2>(R.id.viewPagerDetail)
        this.viewPager = viewPager
        val btnBack = findViewById<ImageView>(R.id.btnBack)
        val btnMoreMenu = findViewById<ImageView>(R.id.btnMoreMenu)
        val btnEditTags = findViewById<ImageView>(R.id.btnEditTags)
        overlayButtons = listOf(btnBack, btnMoreMenu, btnEditTags)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        dismissThresholdPx = 120 * resources.displayMetrics.density

        btnBack.setOnClickListener { finish() }


        // MainActivity에서 넘겨준 전체 사진 리스트와 인덱스를 받습니다.
        val photoUris = intent.getStringArrayListExtra("photo_uris") ?: return
        var currentIndex = intent.getIntExtra("current_index", 0)

        val adapter = DetailPagerAdapter(photoUris)
        viewPager.adapter = adapter
        viewPager.setCurrentItem(currentIndex, false)

        btnEditTags.setOnClickListener {
            LabelEditDialog(this, photoUris[viewPager.currentItem]) {}.show()
        }

        // 우측 상단 메뉴 버튼: "상세정보 보기" / "태그" 두 가지를 제공한다
        btnMoreMenu.setOnClickListener {
            val popup = PopupMenu(this, btnMoreMenu)
            popup.menuInflater.inflate(R.menu.detail_menu, popup.menu)
            popup.setOnMenuItemClickListener { menuItem ->
                when (menuItem.itemId) {
                    R.id.menu_view_info -> {
                        showPhotoInfoDialog(photoUris[currentIndex])
                        true
                    }
                    R.id.menu_edit_tags -> {
                        LabelEditDialog(this, photoUris[currentIndex]) {}.show()
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                currentIndex = position
            }
        })
    }

    // "상세정보 보기" 메뉴 선택 시 날짜/해상도/용량을 별도 창(다이얼로그)으로 보여준다
    private fun showPhotoInfoDialog(photoUri: String) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_photo_info, null)
        val tvInfoDate = view.findViewById<TextView>(R.id.tvInfoDate)
        val tvInfoSize = view.findViewById<TextView>(R.id.tvInfoSize)
        val btnClose = view.findViewById<TextView>(R.id.btnCloseInfoDialog)

        loadPhotoDetails(Uri.parse(photoUri), tvInfoDate, tvInfoSize)

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .create()
        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun loadPhotoDetails(uri: Uri, tvDate: TextView, tvSize: TextView) {
        val projection = arrayOf(
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.SIZE
        )

        contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val dateTaken = cursor.getLong(0)
                val width = cursor.getInt(1)
                val height = cursor.getInt(2)
                val sizeBytes = cursor.getLong(3)

                if (dateTaken > 0) {
                    val dateFormat = SimpleDateFormat("yyyy년 M월 d일 HH:mm", Locale.KOREAN)
                    tvDate.text = dateFormat.format(Date(dateTaken))
                } else {
                    tvDate.text = "날짜 정보 없음"
                }

                var detailText = ""
                if (width > 0 && height > 0) {
                    detailText += "${width}x${height}  ·  "
                }
                if (sizeBytes > 0) {
                    val sizeMb = sizeBytes / (1024.0 * 1024.0)
                    detailText += String.format("%.2f MB", sizeMb)
                }
                tvSize.text = detailText.ifEmpty { "상세 정보 없음" }
            }
        }
    }
}