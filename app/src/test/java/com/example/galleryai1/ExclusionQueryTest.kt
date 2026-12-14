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
}
