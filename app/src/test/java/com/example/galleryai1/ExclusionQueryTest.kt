package com.example.galleryai1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [splitExclusionQuery] — iOS 버전의 includedLabels/excludedLabels에 대응하는 규칙 기반 제외 검색 파서. */
class ExclusionQueryTest {

    @Test
    fun `부정 표현이 없으면 원문 그대로`() {
        val q = splitExclusionQuery("강아지가 바다에서 노는 사진")
        assertEquals("강아지가 바다에서 노는 사진", q.includeText)
        assertTrue(q.excludedTerms.isEmpty())
    }

    @Test
    fun `빼고 - 앞 단어가 제외 대상`() {
        val q = splitExclusionQuery("강아지 빼고 바다 사진")
        assertEquals("바다 사진", q.includeText)
        assertEquals(listOf("강아지"), q.excludedTerms)
    }

    @Test
    fun `없는 - 조사 붙은 원형을 그대로 넘긴다`() {
        val q = splitExclusionQuery("사람이 없는 바다 사진")
        assertEquals("바다 사진", q.includeText)
        assertEquals(listOf("사람이"), q.excludedTerms)
    }

    @Test
    fun `붙여 쓴 부정 표현도 잡는다`() {
        val q = splitExclusionQuery("사람없는 풍경")
        assertEquals("풍경", q.includeText)
        assertEquals(listOf("사람"), q.excludedTerms)
    }

    @Test
    fun `접속 조사로 이어진 여러 대상을 같이 제외한다`() {
        val q = splitExclusionQuery("강아지랑 고양이 말고 다른 동물")
        assertEquals("다른 동물", q.includeText)
        assertEquals(listOf("강아지", "고양이"), q.excludedTerms)
    }

    @Test
    fun `제외하고가 제외로 잘리지 않는다`() {
        val q = splitExclusionQuery("음식 제외하고 2024년 사진")
        assertEquals("2024년 사진", q.includeText)
        assertEquals(listOf("음식"), q.excludedTerms)
    }

    @Test
    fun `제외 조건만 있는 문장`() {
        val q = splitExclusionQuery("사람 없는 사진")
        assertEquals("사진", q.includeText)
        assertEquals(listOf("사람"), q.excludedTerms)
        assertTrue(!SearchSynonyms.hasMeaningfulContent(q.includeText))
    }

    @Test
    fun `맨 앞에 홀로 있는 부정 표현은 무시`() {
        val q = splitExclusionQuery("없는 사진")
        assertEquals("없는 사진", q.includeText)
        assertTrue(q.excludedTerms.isEmpty())
    }

    @Test
    fun `제외 대상 확장 - 고양이는 조사로 오분리돼도 원형과 사전 대응어가 남는다`() {
        val terms = SearchSynonyms.expandExcludedTerm("고양이")
        assertTrue(terms.contains("고양이"))
        assertTrue("사전 대응어 cat 포함: $terms", terms.contains("cat"))
    }

    @Test
    fun `제외 대상 확장 - 조사 붙은 사람은 에서 사람이 나온다`() {
        val terms = SearchSynonyms.expandExcludedTerm("사람은")
        assertTrue(terms.contains("사람"))
        assertTrue("사전 대응어 person 포함: $terms", terms.contains("person"))
    }

    // ---------- 2026-12-15 부정문 수정 ----------

    private fun assertSplit(query: String, include: String, excluded: List<String>) {
        val q = splitExclusionQuery(query)
        assertEquals("include of '$query'", include, q.includeText)
        assertEquals("excluded of '$query'", excluded, q.excludedTerms)
    }

    // 고치기 전엔 "안"을 부정으로 못 잡아서 "사람"이 포함 조건이 됐다(오히려 사람 사진만 나옴).
    @Test fun `안 나온 - 2토큰 부정`() = assertSplit("사람 안 나온 사진", "사진", listOf("사람"))
    @Test fun `안 보이는 - 조사 붙은 대상`() = assertSplit("사람이 안 보이는 바다", "바다", listOf("사람이"))
    @Test fun `안 찍힌`() = assertSplit("강아지 안 찍힌 사진", "사진", listOf("강아지"))
    @Test fun `안 들어간`() = assertSplit("음식 안 들어간 사진", "사진", listOf("음식"))
    @Test fun `안 담긴`() = assertSplit("사람 안 담긴 풍경", "풍경", listOf("사람"))
    @Test fun `안 나오는`() = assertSplit("사람 안 나오는 바다", "바다", listOf("사람"))
    @Test fun `못 찍혀`() = assertSplit("고양이 못 찍혀 있는 사진", "있는 사진", listOf("고양이"))
    @Test fun `붙여 쓴 안나온`() = assertSplit("사람 안나온 바다", "바다", listOf("사람"))
    @Test fun `대상까지 붙은 사람안나온`() = assertSplit("사람안나온 바다", "바다", listOf("사람"))
    @Test fun `대상까지 붙은 사람이안보이는`() = assertSplit("사람이안보이는 사진", "사진", listOf("사람이"))

    @Test fun `없음`() = assertSplit("사람 없음", "", listOf("사람"))
    @Test fun `없어`() = assertSplit("사람이 없어", "", listOf("사람이"))
    @Test fun `없어요`() = assertSplit("바다 사진인데 사람 없어요", "바다 사진인데", listOf("사람"))
    @Test fun `없었던`() = assertSplit("사람 없었던 바다", "바다", listOf("사람"))
    @Test fun `없던`() = assertSplit("사람 없던 공원", "공원", listOf("사람"))
    @Test fun `없는데`() = assertSplit("사람 없는데 바다", "바다", listOf("사람"))
    @Test fun `아닌`() = assertSplit("강아지 아닌 동물", "동물", listOf("강아지"))
    @Test fun `아니고`() = assertSplit("고양이 아니고 강아지", "강아지", listOf("고양이"))
    @Test fun `제외시켜`() = assertSplit("음식 제외시켜 줘", "줘", listOf("음식"))
    @Test fun `붙여 쓴 없음`() = assertSplit("사람없음", "", listOf("사람"))

    @Test fun `아무도 없는`() = assertSplit("아무도 없는 바다", "바다", listOf("사람"))
    @Test fun `누구도 없는`() = assertSplit("누구도 없는 공원", "공원", listOf("사람"))
    @Test fun `아무 없는`() = assertSplit("아무 없는 거리", "거리", listOf("사람"))
    @Test fun `아무도 안 나온`() = assertSplit("아무도 안 나온 사진", "사진", listOf("사람"))
    @Test fun `누구 없는`() = assertSplit("누구 없는 해변", "해변", listOf("사람"))

    @Test fun `하나도 - 강조 부사 건너뜀`() = assertSplit("사람 하나도 없는 사진", "사진", listOf("사람"))
    @Test fun `전혀 안 나온`() = assertSplit("사람 전혀 안 나온 사진", "사진", listOf("사람"))
    @Test fun `아예 없는`() = assertSplit("사람이 아예 없는 바다", "바다", listOf("사람이"))
    @Test fun `절대 안 보이는`() = assertSplit("사람 절대 안 보이는 사진", "사진", listOf("사람"))
    @Test fun `완전히 없는`() = assertSplit("사람 완전히 없는 공원", "공원", listOf("사람"))
    @Test fun `강조 부사가 붙어 있어도 건너뜀`() = assertSplit("사람 하나도없는 사진", "사진", listOf("사람"))
    @Test fun `강조 부사 뒤 붙여 쓴 안나온`() = assertSplit("사람이 하나도 안나온 사진", "사진", listOf("사람이"))

    @Test fun `인물 없는 풍경`() {
        assertSplit("인물 없는 풍경", "풍경", listOf("인물"))
        val terms = SearchSynonyms.expandExcludedTerm("인물")
        assertTrue("인물 → person: $terms", terms.contains("person"))
    }

    @Test fun `접속 조사와 안 나온 조합`() = assertSplit("강아지랑 고양이 안 나온 사진", "사진", listOf("강아지", "고양이"))
    @Test fun `제외 표현 두 개`() = assertSplit("강아지 빼고 사람 없는 바다", "바다", listOf("강아지", "사람"))

    // ---------- 반드시 유지: 오탐 없음 ----------
    @Test fun `방 안에 있는 - 장소의 안은 부정이 아니다`() = assertSplit("방 안에 있는 고양이", "방 안에 있는 고양이", emptyList())
    @Test fun `안경 쓴 사람`() = assertSplit("안경 쓴 사람", "안경 쓴 사람", emptyList())
    @Test fun `안 뒤가 동사가 아니면 부정 아님`() = assertSplit("집 안 풍경", "집 안 풍경", emptyList())
    @Test fun `맨 앞의 안 나온은 무시`() = assertSplit("안 나온 사진", "안 나온 사진", emptyList())
    @Test fun `맨 앞의 강조부사+없는은 무시`() = assertSplit("하나도 없는 사진", "하나도 없는 사진", emptyList())
    @Test fun `연못 있는 공원은 부정 아님`() = assertSplit("연못있는 공원", "연못있는 공원", emptyList())
    @Test fun `안에 있던 고양이`() = assertSplit("상자 안에 있던 고양이", "상자 안에 있던 고양이", emptyList())
    @Test fun `끝에 혼자 있는 안`() = assertSplit("고양이 안", "고양이 안", emptyList())
    @Test fun `빈 문자열`() = assertSplit("   ", "", emptyList())
}
