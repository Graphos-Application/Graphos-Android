package com.example.galleryai1

/**
 * 검색어를 "찾을 대상"과 "빼야 할 대상"으로 나눈 결과.
 *
 * iOS 버전은 Apple Intelligence(온디바이스 LLM)로 질의를 `includedLabels`/`excludedLabels`로
 * 나누는데, 안드로이드는 그 LLM이 없으므로(Gemini Nano는 기기별 서버 승인 문제로 배제 —
 * PROJECT_NOTES 참고) 한국어 부정 표현("빼고", "제외", "말고", "없는" …)을 규칙 기반으로 잡는다.
 *
 * @property includeText 부정 표현과 제외 대상을 걷어낸 나머지 문장(기존 검색 파이프라인에 그대로 넘긴다)
 * @property excludedTerms 제외 대상 단어 원형(조사가 붙어 있을 수 있음, 예: "사람은", "고양이").
 *   조사는 여기서 떼지 않는다 — "고양이"의 "이", "가을"의 "을"처럼 명사 끝 음절과 조사가 겹쳐서
 *   여기서 자르면 단어가 망가진다. 원형+조사 뗀 형태를 둘 다 후보로 만드는 건
 *   [SearchSynonyms.expandExcludedTerm]이 맡는다.
 */
data class ExclusionQuery(val includeText: String, val excludedTerms: List<String>)

// 앞 단어를 "제외 대상"으로 만드는 표현. 긴 것부터 검사해야 "제외하고"가 "제외"로 잘못 잘리지 않는다.
private val NEGATION_KEYWORDS = listOf(
    "제외하고", "제외해줘", "제외해서", "제외한", "제외",
    "빼고", "빼줘", "빼서", "뺀", "빼",
    "말고",
    "없는", "없이", "없고"
).sortedByDescending { it.length }

// "강아지랑 고양이 빼고"처럼 제외 대상이 접속 조사로 이어져 있을 때 앞 단어까지 같이 제외한다.
private val CONJUNCTION_SUFFIXES = listOf("이랑", "하고", "이나", "랑", "와", "과", "나")

/**
 * [query]에서 부정 표현을 찾아 [ExclusionQuery]로 나눈다. 부정 표현이 없으면 원문을 그대로
 * [ExclusionQuery.includeText]로 돌려준다(기존 검색 동작에 영향 없음).
 *
 * 예) "강아지 빼고 바다 사진" → include "바다 사진", exclude [강아지]
 *     "사람 없는 바다" → include "바다", exclude [사람]
 *     "강아지랑 고양이 말고 다 보여줘" → include "다 보여줘", exclude [강아지, 고양이]
 *
 * Android 의존 없는 순수 함수(프로젝트 컨벤션대로 object 밖 top-level, JUnit으로 테스트).
 */
internal fun splitExclusionQuery(query: String): ExclusionQuery {
    val tokens = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return ExclusionQuery("", emptyList())

    val consumed = BooleanArray(tokens.size)
    val excluded = mutableListOf<String>()

    for (i in tokens.indices) {
        if (consumed[i]) continue
        val token = tokens[i].trimEnd('.', ',', '!', '?', '~')

        // 1) 토큰 자체가 부정 표현("빼고") → 바로 앞 단어가 제외 대상
        // 2) 붙여 쓴 경우("사람없는") → 부정 표현을 뗀 앞부분이 제외 대상(오탐을 줄이려 2글자 이상 표현만)
        val exact = NEGATION_KEYWORDS.firstOrNull { token == it }
        val attached = if (exact == null) {
            NEGATION_KEYWORDS.firstOrNull { it.length >= 2 && token.length > it.length && token.endsWith(it) }
        } else null
        if (exact == null && attached == null) continue

        val targets = mutableListOf<String>()
        var j: Int
        if (attached != null) {
            targets.add(token.removeSuffix(attached))
            j = i - 1
        } else {
            if (i == 0 || consumed[i - 1]) continue // 앞에 대상이 없는 부정 표현은 무시
            targets.add(tokens[i - 1])
            consumed[i - 1] = true
            j = i - 2
        }
        consumed[i] = true

        // "강아지랑 고양이 빼고": 앞 단어가 접속 조사로 끝나면 그 단어도 같이 제외한다.
        while (j >= 0 && !consumed[j]) {
            val conj = CONJUNCTION_SUFFIXES.firstOrNull { tokens[j].length > it.length && tokens[j].endsWith(it) }
                ?: break
            targets.add(0, tokens[j].removeSuffix(conj))
            consumed[j] = true
            j--
        }

        for (t in targets) {
            val term = t.trimEnd('.', ',', '!', '?', '~')
            if (term.isNotEmpty() && term !in excluded) excluded.add(term)
        }
    }

    if (excluded.isEmpty()) return ExclusionQuery(query.trim(), emptyList())
    val include = tokens.filterIndexed { idx, _ -> !consumed[idx] }.joinToString(" ")
    return ExclusionQuery(include, excluded)
}
