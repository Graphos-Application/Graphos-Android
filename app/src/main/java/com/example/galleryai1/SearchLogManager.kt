package com.example.galleryai1

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * 검색 기록 저장 + CSV 내보내기. iOS 버전의 `SearchLogManager`와 같은 동작을 맞춘다:
 * - 검색 결과 유무와 상관없이 사용자가 실제로 제출한 검색어를 기록(앞뒤 공백 제거, 빈 검색 제외)
 * - 내보내기는 전체 기록을 매번 다시 쓰고, 헤더 `searchDate,searchPrompt` / 날짜 형식
 *   `yyyy-MM-dd HH:mm:ss`(기기 현지 시간) / UTF-8 BOM / RFC 4180 따옴표 이스케이프까지 동일하게 해서
 *   두 플랫폼 CSV를 그대로 이어 붙여 분석할 수 있게 한다.
 *
 * iOS는 앱 Documents 폴더에 쓰지만, 안드로이드는 앱 전용 폴더가 사용자에게 안 보이므로
 * 공용 "다운로드" 폴더(MediaStore.Downloads)에 저장한다 — 파일 앱에서 바로 찾을 수 있다.
 */
object SearchLogManager {
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 검색 기록 1건 저장(fire-and-forget). 검색 빈도가 낮아서 매번 바로 쓴다. */
    fun save(context: Context, rawPrompt: String, searchDateMillis: Long = System.currentTimeMillis()) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return
        val appContext = context.applicationContext
        executor.execute {
            AppDatabase.getInstance(appContext).searchLogDao()
                .insert(SearchLogEntity(searchDate = searchDateMillis, searchPrompt = prompt))
        }
    }

    /**
     * 전체 기록을 CSV로 내보낸다. [onResult]는 메인 스레드에서 (저장 위치 설명, 기록 건수)로 불리고,
     * 실패하면 위치가 null이다.
     */
    fun exportCsv(context: Context, onResult: (location: String?, count: Int) -> Unit) {
        val appContext = context.applicationContext
        executor.execute {
            val logs = AppDatabase.getInstance(appContext).searchLogDao().getAll()
            val csv = buildSearchLogCsv(logs.map { it.searchDate to it.searchPrompt }, TimeZone.getDefault())
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "graphos_search_logs_$stamp.csv"
            val location = try {
                writeToDownloads(appContext, fileName, csv.toByteArray(Charsets.UTF_8))
            } catch (_: Exception) {
                null
            }
            mainHandler.post { onResult(location, logs.size) }
        }
    }

    private fun writeToDownloads(context: Context, fileName: String, bytes: ByteArray): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert 실패")
            try {
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("출력 스트림 열기 실패")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return "다운로드/$fileName"
        }
        // API 26~28: 공용 다운로드 폴더에 쓰려면 저장소 쓰기 권한이 필요해서, 권한 없이 쓸 수 있는
        // 앱 전용 외부 폴더에 저장한다.
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val file = File(dir, fileName)
        file.writeBytes(bytes)
        return file.absolutePath
    }
}

/**
 * (검색 시각 millis, 검색어) 목록을 iOS 버전과 같은 형식의 CSV 문자열로 만든다(BOM 포함).
 * Android 의존이 없는 순수 함수라 object 밖 top-level에 둔다(프로젝트 컨벤션 — JUnit으로 바로 테스트).
 */
internal fun buildSearchLogCsv(logs: List<Pair<Long, String>>, timeZone: TimeZone): String {
    // 기기의 12시간제/달력 설정과 상관없이 스프레드시트가 날짜로 인식하는 고정 형식(iOS는 en_US_POSIX).
    val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { this.timeZone = timeZone }
    val sb = StringBuilder()
    // Excel은 BOM 없는 UTF-8 CSV를 시스템 인코딩으로 읽어서 한글 검색어가 깨진다.
    sb.append('﻿')
    sb.append("searchDate,searchPrompt\n")
    for ((date, prompt) in logs) {
        sb.append(dateFormat.format(Date(date))).append(',').append(escapeCsvField(prompt)).append('\n')
    }
    return sb.toString()
}

/** 쉼표/큰따옴표/줄바꿈이 있어도 열이 밀리지 않게 항상 큰따옴표로 감싸고 안쪽 따옴표는 두 번 쓴다(RFC 4180). */
internal fun escapeCsvField(field: String): String = "\"" + field.replace("\"", "\"\"") + "\""
