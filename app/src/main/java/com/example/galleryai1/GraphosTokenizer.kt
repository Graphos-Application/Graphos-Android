package com.example.galleryai1

import java.io.BufferedReader
import java.io.InputStream
import java.io.Reader

/**
 * Graphos SigLIP 2 텍스트 인코더용 토크나이저(Gemma SentencePiece BPE + byte fallback).
 * iOS `Graphos_Service/CoreML/GraphosBPETokenizer.swift`와 같은 알고리즘이고, 같은
 * `graphos_tokenizer.json`을 그대로 읽는다.
 *
 * 1) trim → 빈 문자열이면 [eos, pad...]
 * 2) " " → "▁"(U+2581) 치환(선행 ▁ 없음, 대소문자 유지)
 * 3) 문자 단위 분해 — vocab에 없는 문자는 UTF-8 바이트 토큰 "<0xXX>"로 폴백
 * 4) merges 순위가 가장 낮은 인접쌍을 반복 병합
 * 5) vocab ID로 변환 → 최대 (maxLength-1)개로 자르고 eos 부착 → maxLength까지 pad
 *
 * iOS와 다른 점 하나: Swift는 `Character`(자소 클러스터) 단위로 나누지만 여기선 유니코드 코드포인트
 * 단위로 나눈다. 원본 Gemma 토크나이저(그리고 파이썬 검증 스크립트)가 코드포인트 단위라서다.
 * 한글 완성형/영문/단일 코드포인트 이모지에선 결과가 같고, "❤️"처럼 변형 선택자가 붙는 이모지에서만
 * 차이가 날 수 있다.
 *
 * 성능: merges 20만 개를 매번 문자열 쌍으로 탐색하지 않도록 (왼쪽 ID, 오른쪽 ID) → (순위, 결과 ID)를
 * Long 키 해시맵 하나로 한 번만 만든다(merge 입력/결과가 전부 vocab에 있다는 걸 파이썬으로 확인함).
 */
class GraphosTokenizer private constructor(
    private val vocab: HashMap<String, Int>,
    private val mergeTable: LongLongHashMap,
    val padId: Int,
    val eosId: Int,
    val unkId: Int,
    val maxLength: Int
) {
    fun encode(text: String): LongArray {
        val out = LongArray(maxLength) { padId.toLong() }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            out[0] = eosId.toLong()
            return out
        }
        val normalized = trimmed.replace(' ', SPACE_MARK)

        // 심볼은 vocab ID로 다룬다. vocab에 없는 바이트 토큰(실제로는 "<0x09>" 하나뿐)은 음수 인덱스로
        // unknownSymbols에 문자열을 보관해 두고, 마지막 ID 변환 때 iOS와 똑같이 처리한다.
        val unknownSymbols = ArrayList<String>(0)
        var symbols = IntArray(normalized.length * 4)
        var count = 0
        var i = 0
        while (i < normalized.length) {
            val cp = normalized.codePointAt(i)
            val piece = String(Character.toChars(cp))
            i += Character.charCount(cp)
            val id = vocab[piece]
            if (id != null) {
                symbols[count++] = id
            } else {
                for (b in piece.toByteArray(Charsets.UTF_8)) {
                    val byteToken = byteTokenName(b.toInt() and 0xFF)
                    val byteId = vocab[byteToken]
                    symbols[count++] = byteId ?: run {
                        unknownSymbols.add(byteToken)
                        -unknownSymbols.size
                    }
                }
            }
        }

        // BPE 병합: 순위가 가장 낮은 쌍을 찾아 왼쪽부터 겹치지 않게 전부 병합 — 더 병합할 쌍이 없을 때까지.
        while (count > 1) {
            var bestRank = Int.MAX_VALUE
            var bestLeft = 0
            var bestRight = 0
            var bestResult = 0
            for (k in 0 until count - 1) {
                val l = symbols[k]
                val r = symbols[k + 1]
                if (l < 0 || r < 0) continue
                val packed = mergeTable.get(pairKey(l, r))
                if (packed == LongLongHashMap.MISSING) continue
                val rank = (packed ushr 32).toInt()
                if (rank < bestRank) {
                    bestRank = rank
                    bestLeft = l
                    bestRight = r
                    bestResult = packed.toInt()
                }
            }
            if (bestRank == Int.MAX_VALUE) break
            val merged = IntArray(count)
            var n = 0
            var k = 0
            while (k < count) {
                if (k < count - 1 && symbols[k] == bestLeft && symbols[k + 1] == bestRight) {
                    merged[n++] = bestResult
                    k += 2
                } else {
                    merged[n++] = symbols[k]
                    k++
                }
            }
            symbols = merged
            count = n
        }

        val ids = ArrayList<Int>(count + 4)
        for (k in 0 until count) {
            val s = symbols[k]
            if (s >= 0) {
                ids.add(s)
            } else {
                // iOS와 동일: vocab에 없는 심볼은 그 문자열의 UTF-8 바이트를 다시 바이트 토큰으로 바꾼다.
                for (b in unknownSymbols[-s - 1].toByteArray(Charsets.UTF_8)) {
                    ids.add(vocab[byteTokenName(b.toInt() and 0xFF)] ?: unkId)
                }
            }
        }
        val kept = minOf(ids.size, maxLength - 1)
        for (k in 0 until kept) out[k] = ids[k].toLong()
        out[kept] = eosId.toLong()
        return out
    }

    companion object {
        private const val SPACE_MARK = '▁'

        private fun byteTokenName(b: Int): String = "<0x%02X>".format(b)
        private fun pairKey(left: Int, right: Int): Long = (left.toLong() shl 32) or (right.toLong() and 0xFFFFFFFFL)

        fun load(input: InputStream): GraphosTokenizer =
            input.bufferedReader(Charsets.UTF_8).use { load(it) }

        /** `graphos_tokenizer.json`을 스트리밍으로 읽는다(4.7MB를 트리로 통째로 올리지 않는다). */
        fun load(reader: Reader): GraphosTokenizer {
            val json = MiniJsonReader(if (reader is BufferedReader) reader else reader.buffered())
            val vocab = HashMap<String, Int>(1 shl 17)
            val rawMerges = ArrayList<Array<String>>(210_000)
            var padId = 0
            var eosId = 1
            var unkId = 3
            var maxLength = 64
            json.beginObject()
            while (json.hasNext()) {
                when (json.nextName()) {
                    "vocab" -> {
                        json.beginObject()
                        while (json.hasNext()) {
                            val token = json.nextName()
                            vocab[token] = json.nextInt()
                        }
                        json.endObject()
                    }
                    "merges" -> {
                        json.beginArray()
                        while (json.hasNext()) {
                            json.beginArray()
                            val a = json.nextString()
                            val b = json.nextString()
                            while (json.hasNext()) json.skipValue()
                            json.endArray()
                            rawMerges.add(arrayOf(a, b))
                        }
                        json.endArray()
                    }
                    "pad_id" -> padId = json.nextInt()
                    "eos_id" -> eosId = json.nextInt()
                    "unk_id" -> unkId = json.nextInt()
                    "max_length" -> maxLength = maxOf(json.nextInt(), 8)
                    else -> json.skipValue()
                }
            }
            json.endObject()

            val table = LongLongHashMap(rawMerges.size)
            for ((rank, pair) in rawMerges.withIndex()) {
                val left = vocab[pair[0]] ?: continue
                val right = vocab[pair[1]] ?: continue
                val result = vocab[pair[0] + pair[1]] ?: continue
                val key = pairKey(left, right)
                // 같은 쌍이 두 번 나오면 먼저 나온(순위가 낮은) 것을 유지한다.
                if (table.get(key) == LongLongHashMap.MISSING) {
                    table.put(key, (rank.toLong() shl 32) or (result.toLong() and 0xFFFFFFFFL))
                }
            }
            return GraphosTokenizer(vocab, table, padId, eosId, unkId, maxLength)
        }
    }
}

/** 박싱 없는 Long→Long 오픈 어드레싱 해시맵(merge 표 20만 개용). 값 [MISSING]은 "없음"을 뜻한다. */
internal class LongLongHashMap(expectedSize: Int) {
    private val capacity: Int
    private val keys: LongArray
    private val values: LongArray
    private val used: BooleanArray

    init {
        var cap = 16
        while (cap < expectedSize * 2) cap = cap shl 1
        capacity = cap
        keys = LongArray(cap)
        values = LongArray(cap)
        used = BooleanArray(cap)
    }

    private fun slot(key: Long): Int {
        var h = key * -0x61c8864680b583ebL // 피보나치 해싱
        h = h xor (h ushr 29)
        return (h.toInt()) and (capacity - 1)
    }

    fun put(key: Long, value: Long) {
        var i = slot(key)
        while (used[i] && keys[i] != key) i = (i + 1) and (capacity - 1)
        used[i] = true
        keys[i] = key
        values[i] = value
    }

    fun get(key: Long): Long {
        var i = slot(key)
        while (used[i]) {
            if (keys[i] == key) return values[i]
            i = (i + 1) and (capacity - 1)
        }
        return MISSING
    }

    companion object {
        const val MISSING = Long.MIN_VALUE
    }
}

/**
 * 토크나이저 JSON 전용 최소 스트리밍 파서(android.util.JsonReader와 비슷한 사용법).
 * android.util.JsonReader / org.json은 JVM 단위 테스트에서 스텁이라 못 써서 직접 구현했다.
 * 지원: 객체/배열/문자열(\\uXXXX·서로게이트 포함 이스케이프)/숫자/true/false/null.
 */
internal class MiniJsonReader(private val reader: Reader) {
    // Reader.read()를 문자마다 부르면(동기화 락) 4.7MB에서 눈에 띄게 느려서 직접 버퍼링한다.
    private val buffer = CharArray(1 shl 14)
    private var pos = 0
    private var limit = 0

    private fun peekChar(): Int {
        if (pos >= limit) {
            limit = reader.read(buffer, 0, buffer.size)
            pos = 0
            if (limit <= 0) {
                limit = 0
                return -1
            }
        }
        return buffer[pos].code
    }

    private fun readChar(): Int {
        val c = peekChar()
        if (c != -1) pos++
        return c
    }

    private fun skipWhitespaceAndCommas(allowComma: Boolean) {
        while (true) {
            val c = peekChar()
            if (c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code || (allowComma && c == ','.code) || c == ':'.code) {
                readChar()
            } else {
                return
            }
        }
    }

    private fun expect(ch: Char) {
        skipWhitespaceAndCommas(allowComma = true)
        val c = readChar()
        if (c != ch.code) throw IllegalStateException("JSON: '$ch' 예상, '${if (c < 0) "EOF" else c.toChar()}' 발견")
    }

    fun beginObject() = expect('{')
    fun endObject() = expect('}')
    fun beginArray() = expect('[')
    fun endArray() = expect(']')

    fun hasNext(): Boolean {
        skipWhitespaceAndCommas(allowComma = true)
        val c = peekChar()
        return c != '}'.code && c != ']'.code && c != -1
    }

    fun nextName(): String = nextString()

    fun nextString(): String {
        skipWhitespaceAndCommas(allowComma = true)
        if (readChar() != '"'.code) throw IllegalStateException("JSON: 문자열 예상")
        val sb = StringBuilder()
        while (true) {
            val c = readChar()
            when {
                c == -1 -> throw IllegalStateException("JSON: 문자열이 끝나지 않음")
                c == '"'.code -> return sb.toString()
                c == '\\'.code -> {
                    when (val e = readChar()) {
                        '"'.code -> sb.append('"')
                        '\\'.code -> sb.append('\\')
                        '/'.code -> sb.append('/')
                        'b'.code -> sb.append('\b')
                        'f'.code -> sb.append('\u000C')
                        'n'.code -> sb.append('\n')
                        'r'.code -> sb.append('\r')
                        't'.code -> sb.append('\t')
                        'u'.code -> {
                            var v = 0
                            repeat(4) { v = (v shl 4) or Character.digit(readChar(), 16) }
                            sb.append(v.toChar()) // 서로게이트 쌍은 두 번의 \\u로 들어와 그대로 이어 붙는다
                        }
                        else -> throw IllegalStateException("JSON: 잘못된 이스케이프 \\${e.toChar()}")
                    }
                }
                else -> sb.append(c.toChar())
            }
        }
    }

    private fun nextLiteral(): String {
        skipWhitespaceAndCommas(allowComma = true)
        val sb = StringBuilder()
        while (true) {
            val c = peekChar()
            if (c == -1 || c == ','.code || c == '}'.code || c == ']'.code || c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code) break
            sb.append(readChar().toChar())
        }
        return sb.toString()
    }

    fun nextInt(): Int = nextLiteral().toDouble().toInt()

    fun skipValue() {
        skipWhitespaceAndCommas(allowComma = true)
        when (peekChar()) {
            '{'.code -> { beginObject(); while (hasNext()) { nextName(); skipValue() }; endObject() }
            '['.code -> { beginArray(); while (hasNext()) skipValue(); endArray() }
            '"'.code -> nextString()
            else -> nextLiteral()
        }
    }
}
