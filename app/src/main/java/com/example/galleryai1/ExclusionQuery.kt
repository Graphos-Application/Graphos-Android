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
// 2026-12-15: "없음/없어/없었던/아닌" 등 실사용에서 못 잡던 활용형을 추가("사람 없음"이 포함 조건이 돼 0건이던 버그).
private val NEGATION_KEYWORDS = listOf(
    "제외하고", "제외해줘", "제외해서", "제외시켜", "제외한", "제외",
    "빼고", "빼줘", "빼서", "뺀", "빼",
    "말고",
    "없었던", "없는데", "없어요", "없는", "없던", "없음", "없어", "없이", "없고",
    "아니고", "아닌"
).sortedByDescending { it.length }

// "사람 안 나온 사진"처럼 부정 부사("안"/"못") + 동사로 표현하는 경우. 고치기 전엔 "안"이 부정으로
// 인식되지 않아 "사람"이 그대로 포함 조건이 돼 오히려 사람 사진만 나왔다. "방 안에 있는 고양이"의
// "안"(내부)과 구분하려고, 바로 뒤가 아래 동사로 시작할 때만 부정으로 본다.
private val NEGATION_ADVERBS = setOf("안", "못")
private val NEGATED_VERB_PREFIXES = listOf(
    "나온", "나오", "보이", "보인", "찍힌", "찍혀", "있는", "있던", "들어간", "들어가", "담긴"
)
// "못 있는"은 자연스러운 한국어가 아니고, 붙여 쓴 "연못있는"을 "연"+부정으로 오인하지 않게 "못"에선 뺀다.
private val VERBS_NOT_AFTER_MOT = setOf("있는", "있던")

// "사람 하나도 없는 사진"처럼 대상과 부정 표현 사이에 끼는 강조 부사 — 건너뛰고 그 앞 단어를 대상으로 본다.
private val EMPHASIS_ADVERBS = setOf("하나도", "전혀", "아예", "절대", "완전히", "아무것도")

// "아무도 없는 바다" — 대상이 사람을 가리키는 부정 대명사면 "사람"으로 바꾼다.
private val NOBODY_WORDS = setOf("아무도", "누구도", "아무", "누구")
private const val NOBODY_TARGET = "사람"

// "강아지랑 고양이 빼고"처럼 제외 대상이 접속 조사로 이어져 있을 때 앞 단어까지 같이 제외한다.
private val CONJUNCTION_SUFFIXES = listOf("이랑", "하고", "이나", "랑", "와", "과", "나")

private fun cleanToken(token: String): String = token.trimEnd('.', ',', '!', '?', '~')

private fun startsWithNegatedVerb(adverb: String, rest: String): Boolean =
    NEGATED_VERB_PREFIXES.any { verb ->
        rest.startsWith(verb) && !(adverb == "못" && verb in VERBS_NOT_AFTER_MOT)
    }

/**
 * 한 토큰 안에 "안/못 + 동사"가 붙어 있는지("안나온", "사람안나온") 찾는다.
 * 찾으면 부정 부사 앞부분(대상, 없으면 빈 문자열)을 돌려주고, 없으면 null.
 */
private fun findAttachedAdverbNegation(token: String): String? {
    for (idx in token.indices) {
        val adverb = token[idx].toString()
        if (adverb !in NEGATION_ADVERBS) continue
        if (startsWithNegatedVerb(adverb, token.substring(idx + 1))) return token.substring(0, idx)
    }
    return null
}

private fun normalizeTarget(term: String): String {
    if (term in NOBODY_WORDS) return NOBODY_TARGET
    val withoutParticle = term.removeSuffix("가").removeSuffix("도")
    return if (withoutParticle in NOBODY_WORDS) NOBODY_TARGET else term
}

/**
 * [query]에서 부정 표현을 찾아 [ExclusionQuery]로 나눈다. 부정 표현이 없으면 원문을 그대로
 * [ExclusionQuery.includeText]로 돌려준다(기존 검색 동작에 영향 없음).
 *
 * 예) "강아지 빼고 바다 사진" → include "바다 사진", exclude [강아지]
 *     "사람 없는 바다" → include "바다", exclude [사람]
 *     "사람 안 나온 사진" → include "사진", exclude [사람]
 *     "사람 하나도 없는 사진" → include "사진", exclude [사람] (강조 부사 건너뜀)
 *     "아무도 없는 바다" → include "바다", exclude [사람]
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
        val token = cleanToken(tokens[i])

        // 부정 표현이 차지하는 토큰 범위(i..negEnd)와, 같은 토큰에 붙어 있는 대상(있으면).
        var negEnd = i
        val attachedTarget: String?
        if (token in NEGATION_ADVERBS) {
            // 1) "안 나온" — 다음 토큰이 동사여야만 부정(2토큰 소비). "방 안에"는 여기 안 걸린다.
            val next = tokens.getOrNull(i + 1)?.let(::cleanToken) ?: continue
            if (consumed[i + 1] || !startsWithNegatedVerb(token, next)) continue
            negEnd = i + 1
            attachedTarget = null
        } else {
            // 2) "안나온"/"사람안나온" — 부정 부사+동사가 한 토큰에 붙은 경우
            // 3) "빼고"(토큰 자체) / "사람없는"(붙여 씀, 오탐을 줄이려 2글자 이상 표현만)
            val adverbPrefix = findAttachedAdverbNegation(token)
            attachedTarget = if (adverbPrefix != null) {
                adverbPrefix
            } else {
                val exact = NEGATION_KEYWORDS.firstOrNull { token == it }
                val attached = if (exact == null) {
                    NEGATION_KEYWORDS.firstOrNull { it.length >= 2 && token.length > it.length && token.endsWith(it) }
                } else null
                when {
                    exact != null -> ""
                    attached != null -> token.removeSuffix(attached)
                    else -> continue
                }
            }
        }

        // 대상 찾기: 붙어 있는 대상이 강조 부사("하나도없는")면 무시하고 앞 토큰에서 찾는다.
        val newlyConsumed = mutableListOf<Int>()
        var target: String? = attachedTarget?.takeIf { it.isNotEmpty() && it !in EMPHASIS_ADVERBS }
        var j = i - 1
        if (target == null) {
            while (j >= 0 && !consumed[j] && cleanToken(tokens[j]) in EMPHASIS_ADVERBS) {
                newlyConsumed.add(j)
                j--
            }
            if (j < 0 || consumed[j]) continue // 앞에 대상이 없는 부정 표현은 무시
            target = tokens[j]
            newlyConsumed.add(j)
            j--
        }
        for (idx in i..negEnd) consumed[idx] = true
        newlyConsumed.forEach { consumed[it] = true }

        val targets = mutableListOf<String>(target)
        // "강아지랑 고양이 빼고": 앞 단어가 접속 조사로 끝나면 그 단어도 같이 제외한다.
        while (j >= 0 && !consumed[j]) {
            val conj = CONJUNCTION_SUFFIXES.firstOrNull { tokens[j].length > it.length && tokens[j].endsWith(it) }
                ?: break
            targets.add(0, tokens[j].removeSuffix(conj))
            consumed[j] = true
            j--
        }

        for (t in targets) {
            val term = normalizeTarget(cleanToken(t))
            if (term.isNotEmpty() && term !in excluded) excluded.add(term)
        }
    }

    if (excluded.isEmpty()) return ExclusionQuery(query.trim(), emptyList())
    val include = tokens.filterIndexed { idx, _ -> !consumed[idx] }.joinToString(" ")
    return ExclusionQuery(include, excluded)
}
