package com.example.galleryai1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** [buildSearchLogCsv] — iOS 버전 SearchLogManager.exportSearchLogsAsCSV()와 같은 형식인지 검증. */
class SearchLogCsvTest {
    private val utc = TimeZone.getTimeZone("UTC")

    @Test
    fun `BOM과 iOS와 같은 헤더로 시작한다`() {
        val csv = buildSearchLogCsv(emptyList(), utc)
        assertTrue(csv.startsWith("﻿"))
        assertEquals("﻿searchDate,searchPrompt\n", csv)
    }

    @Test
    fun `날짜는 고정 형식, 검색어는 항상 따옴표로 감싼다`() {
        // 2026-12-14 09:30:05 UTC
        val millis = 1797240605000L
        val csv = buildSearchLogCsv(listOf(millis to "바다 사진"), utc)
        assertEquals("﻿searchDate,searchPrompt\n2026-12-14 09:30:05,\"바다 사진\"\n", csv)
    }

    @Test
    fun `쉼표와 따옴표가 있어도 열이 밀리지 않는다`() {
        assertEquals("\"강아지, \"\"고양이\"\"\"", escapeCsvField("강아지, \"고양이\""))
    }
}
