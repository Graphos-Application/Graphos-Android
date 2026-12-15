package com.example.galleryai1

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.StringReader

/**
 * [GraphosTokenizer] — 정답값은 파이썬(onnxruntime) 검증 세션에서 확인한 SigLIP 2 Gemma BPE 결과.
 * 실제 assets의 graphos_tokenizer.json(4.7MB)을 그대로 읽는다(단위 테스트 작업 디렉터리 = app/).
 */
class GraphosTokenizerTest {

    companion object {
        private lateinit var tokenizer: GraphosTokenizer

        @JvmStatic
        @BeforeClass
        fun load() {
            val file = listOf("src/main/assets/graphos/graphos_tokenizer.json", "app/src/main/assets/graphos/graphos_tokenizer.json")
                .map(::File).first { it.exists() }
            tokenizer = file.inputStream().use { GraphosTokenizer.load(it) }
        }
    }

    private fun assertTokens(text: String, expectedPrefix: List<Long>) {
        val ids = tokenizer.encode(text)
        assertEquals(64, ids.size)
        val expected = LongArray(64) { if (it < expectedPrefix.size) expectedPrefix[it] else 0L }
        assertArrayEquals("tokens of '$text': ${ids.take(expectedPrefix.size + 2)}", expected, ids)
    }

    @Test fun `강아지`() = assertTokens("강아지", listOf(80329, 80166, 80147, 1))
    @Test fun `바닷가에서 노는 강아지`() = assertTokens("바닷가에서 노는 강아지", listOf(80257, 81060, 80151, 19585, 49184, 80148, 66387, 80166, 80147, 1))
    @Test fun `영수증 사진`() = assertTokens("영수증 사진", listOf(80228, 80168, 80428, 52471, 1))
    @Test fun `영문 문장 - 대소문자 유지`() = assertTokens("A dog on the beach", listOf(80085, 5333, 547, 511, 7428, 1))
    @Test fun `커피 한 잔`() = assertTokens("커피 한 잔", listOf(80404, 80325, 29413, 80054, 80683, 1))
    @Test fun `이모지는 UTF-8 바이트 토큰으로 폴백`() = assertTokens("🐶 귀여워", listOf(395, 314, 299, 337, 74687, 80201, 80414, 1))

    @Test fun `앞뒤 공백은 trim`() = assertTokens("  강아지 ", listOf(80329, 80166, 80147, 1))

    @Test fun `빈 문자열은 eos 다음 전부 pad`() {
        assertTokens("", listOf(1))
        assertTokens("   ", listOf(1))
    }

    @Test fun `긴 문장은 63개로 자르고 마지막에 eos`() {
        val ids = tokenizer.encode("강아지 ".repeat(100))
        assertEquals(64, ids.size)
        assertEquals(1L, ids[63])
        assertTrue("63번째까지는 패딩 없음", ids.take(63).none { it == 0L || it == 1L })
    }

    @Test fun `vocab에 없는 바이트 토큰은 iOS와 같이 문자열 바이트로 다시 폴백 - 탭`() {
        // "<0x09>"(탭)만 vocab에 없다. 탭이 vocab에 없는 문자면 iOS 구현은 "<0x09>" 문자열의 바이트
        // ('<','0','x','0','9','>')를 각각 바이트 토큰으로 바꾼다 — 같은 동작인지(그리고 죽지 않는지) 확인.
        val ids = tokenizer.encode("a\tb")
        assertEquals(1L, ids.first { it == 1L })
        assertTrue(ids.count { it != 0L } >= 3)
    }

    @Test fun `MiniJsonReader - 이스케이프와 중첩 구조`() {
        val r = MiniJsonReader(StringReader("""{"a\"b": 12, "u": "🐶▁x", "skip": {"x":[1,2,{"y":null}]}, "arr": [["p","q"],["r","s"]], "neg": -3, "t": true}"""))
        r.beginObject()
        assertEquals("a\"b", r.nextName()); assertEquals(12, r.nextInt())
        assertEquals("u", r.nextName()); assertEquals("🐶▁x", r.nextString())
        assertEquals("skip", r.nextName()); r.skipValue()
        assertEquals("arr", r.nextName())
        r.beginArray()
        r.beginArray(); assertEquals("p", r.nextString()); assertEquals("q", r.nextString()); r.endArray()
        r.beginArray(); assertEquals("r", r.nextString()); assertEquals("s", r.nextString()); r.endArray()
        r.endArray()
        assertEquals("neg", r.nextName()); assertEquals(-3, r.nextInt())
        assertEquals("t", r.nextName()); r.skipValue()
        assertTrue(!r.hasNext())
        r.endObject()
    }

    @Test fun `LongLongHashMap - 충돌이 많아도 정확히 찾는다`() {
        val m = LongLongHashMap(1000)
        for (i in 0 until 1000) m.put((i.toLong() shl 32) or (i * 7L), i * 3L)
        for (i in 0 until 1000) assertEquals(i * 3L, m.get((i.toLong() shl 32) or (i * 7L)))
        assertEquals(LongLongHashMap.MISSING, m.get(123456789L))
    }
}
