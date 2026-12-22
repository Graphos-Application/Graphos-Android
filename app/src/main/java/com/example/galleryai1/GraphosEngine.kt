package com.example.galleryai1

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 2026-12-22: Graphos v8 Student Base-384 (W8A32 MatMulNBits INT8 ONNX + FP16 Token Embedding, 768차원).
 * Teacher(SO400M-384) Cross-Modal KD + Hard Negative Mining + 문서/필기 분리 학습이 완료된 v8 세대 모델로,
 * 한국어 검색어를 번역 없이 바로 넣는다(GRAPHOS_ONNX_MODEL_GUIDE.md 참고).
 *
 * 입출력(파이썬 onnxruntime으로 확인):
 * - 이미지: `pixel_values` float32 [1,3,384,384] RGB NCHW, 전처리 pixel*(2/255)-1 → `embedding` [1,768]
 * - 텍스트: `input_ids` int64 [1,64]([GraphosTokenizer]) → `embedding` [1,768]
 * - 두 출력 모두 L2 정규화돼 있어 유사도 = 내적. 정답 점수가 0.12~0.20 수준이라 MobileCLIP용 임계값은 못 쓴다.
 *
 * 주의: onnxruntime 1.22.0에선 이 모델의 MatMulNBits(bits=8, block_size=128)가 x86_64에서
 * "Only 4b quantization is supported for unpacked compute"로 실패한다 — 1.23 이상 필요.
 *
 * 예전 MobileClipEngine(2026-12-15 삭제)과 같은 호출 인터페이스(embedImage/embedText)를 유지했다.
 */
object GraphosEngine {
    const val EMBED_DIM = 768
    const val IMAGE_SIZE = 384
    private const val TAG = "GraphosEngine"

    private const val ASSET_DIR = "graphos"
    private const val IMAGE_MODEL_ASSET = "graphos_image_encoder_int8.onnx"
    private const val TEXT_MODEL_ASSET = "graphos_text_encoder_int8.onnx"
    private const val TOKENIZER_ASSET = "graphos_tokenizer.json"

    // Git LFS oid(= 파일 SHA-256)와 크기. 모델을 바꾸면 이 값만 바꾸면 기기에 복사된 파일도 자동 교체된다
    // (MobileCLIP 시절 "파일명에 버전을 넣어 재복사를 유도"하던 방식 대신 — 해시가 다르면 다시 복사).
    private val IMAGE_MODEL = ModelFile(IMAGE_MODEL_ASSET, 101_465_043L, "1935f2f200e5222a32b118a0266ca733d0b7eb0bb9fe7bb56401754a7df25f00")
    private val TEXT_MODEL = ModelFile(TEXT_MODEL_ASSET, 216_541_363L, "cf84d58c73c2012c7cac4f633717bd6d52e55d317a3261c475d4acb736e4acc7")

    private data class ModelFile(val asset: String, val size: Long, val sha256: String)

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    // 태깅(이미지)과 검색(텍스트)이 서로 다른 스레드에서 동시에 돌 수 있어서 락을 나눴다.
    // 텍스트 인코더(206MB)는 검색/사용자 태그 추가 때만 필요하므로 이미지 쪽과 따로 늦게 로드한다.
    private val imageLock = Any()
    private val textLock = Any()
    private var imageSession: OrtSession? = null
    @Volatile private var textSession: OrtSession? = null
    @Volatile private var tokenizer: GraphosTokenizer? = null

    private fun imageSession(context: Context): OrtSession = synchronized(imageLock) {
        imageSession ?: run {
            val app = context.applicationContext
            cleanUpLegacyModelCopies(app)
            val path = copyAssetVerified(app, IMAGE_MODEL)
            env.createSession(path, OrtSession.SessionOptions()).also { imageSession = it }
        }
    }

    private val textWarmUpStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 텍스트 인코더(206MB)와 토크나이저를 백그라운드에서 미리 올린다. 사용자가 검색창을 열 때 부른다 —
     * 에뮬레이터 실측으로 첫 벡터 검색이 3.4~4.1초(이후 약 1초)였고, 차이는 거의 이 로딩이다.
     * 앱 시작 때 올리지 않는 이유: 메모리가 약 280MB 늘어나서, 검색을 안 하는 사용자까지 부담하게 된다.
     * 이미 올라가 있거나 올리는 중이면 아무것도 안 한다. 검색이 먼저 시작되면 같은 락에서 기다렸다가 재사용한다.
     */
    fun warmUpText(context: Context) {
        if (textSession != null && tokenizer != null) return
        if (!textWarmUpStarted.compareAndSet(false, true)) return
        val app = context.applicationContext
        Thread({
            try {
                textSessionAndTokenizer(app)
            } catch (e: Exception) {
                Log.w(TAG, "text encoder warm-up failed", e)
                textWarmUpStarted.set(false) // 다음 검색창 열 때 다시 시도
            }
        }, "graphos-text-warmup").start()
    }

    private fun textSessionAndTokenizer(context: Context): Pair<OrtSession, GraphosTokenizer> = synchronized(textLock) {
        val session = textSession ?: run {
            val app = context.applicationContext
            val path = copyAssetVerified(app, TEXT_MODEL)
            env.createSession(path, OrtSession.SessionOptions()).also { textSession = it }
        }
        val tok = tokenizer ?: context.applicationContext.assets.open("$ASSET_DIR/$TOKENIZER_ASSET")
            .use { GraphosTokenizer.load(it) }
            .also { tokenizer = it }
        session to tok
    }

    /**
     * 300MB 모델을 바이트 배열로 통째로 읽으면 OOM 위험이 있어(MobileCLIP 때 85MB로도 에뮬레이터 OOM 실측),
     * 최초 1회 filesDir로 스트리밍 복사(64KB 버퍼)한 뒤 파일 경로로 세션을 만든다. 복사하면서 SHA-256을
     * 계산해 LFS 값과 다르면(포인터 파일만 들어간 빌드, 손상 등) 바로 실패시킨다. 이후 실행에선 크기와
     * 기록해 둔 해시만 비교하고 재복사·재해시를 건너뛴다.
     */
    private fun copyAssetVerified(context: Context, model: ModelFile): String {
        val dir = File(context.filesDir, ASSET_DIR).apply { mkdirs() }
        val outFile = File(dir, model.asset)
        val marker = File(dir, "${model.asset}.sha256")
        if (outFile.exists() && outFile.length() == model.size &&
            marker.exists() && marker.readText().trim() == model.sha256
        ) {
            return outFile.absolutePath
        }
        val temp = File(dir, "${model.asset}.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        context.assets.open("$ASSET_DIR/${model.asset}").use { input ->
            temp.outputStream().use { output ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    output.write(buf, 0, n)
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != model.sha256 || temp.length() != model.size) {
            temp.delete()
            throw IllegalStateException(
                "모델 파일 검증 실패: ${model.asset} (크기 ${temp.length()}, sha256 $actual) — git lfs pull 후 다시 빌드할 것"
            )
        }
        outFile.delete()
        if (!temp.renameTo(outFile)) throw IllegalStateException("모델 파일 이동 실패: ${model.asset}")
        marker.writeText(model.sha256)
        return outFile.absolutePath
    }

    // MobileCLIP 시절 filesDir/mobileclip/에 복사해 둔 모델(약 215MB)은 더 이상 안 쓰므로 지운다.
    // (APK assets가 아니라 기기 내부 저장소에 따로 복사된 사본이라 언제든 지워도 안전하다.)
    private fun cleanUpLegacyModelCopies(context: Context) {
        val legacy = File(context.filesDir, "mobileclip")
        if (legacy.exists() && !legacy.deleteRecursively()) Log.w(TAG, "legacy model copies not fully deleted")
    }

    /** 비트맵 하나를 768차원 L2-정규화 임베딩으로 바꾼다. 무거우니 백그라운드 스레드에서 호출할 것. */
    fun embedImage(context: Context, bitmap: Bitmap): FloatArray {
        val session = imageSession(context)
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val input = siglipPreprocess(pixels, w, h, IMAGE_SIZE)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, IMAGE_SIZE.toLong(), IMAGE_SIZE.toLong())).use { tensor ->
            session.run(mapOf("pixel_values" to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                return l2Normalize((result[0].value as Array<FloatArray>)[0])
            }
        }
    }

    /** 검색어/태그명(한국어 그대로) 하나를 768차원 L2-정규화 임베딩으로 바꾼다. */
    fun embedText(context: Context, text: String): FloatArray {
        val (session, tok) = textSessionAndTokenizer(context)
        val ids = tok.encode(text)
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { tensor ->
            session.run(mapOf("input_ids" to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                return l2Normalize((result[0].value as Array<FloatArray>)[0])
            }
        }
    }

    /**
     * 태그 하나의 텍스트 임베딩: 한국어 태그명과 영문명 임베딩을 더해 정규화한 앙상블.
     * 43장 정답지로 비교해 보니(tools/generate_graphos_seed_embeddings.py 참고) 한국어 단독·영문 단독·
     * "a photo of ~"보다 이 조합이 recall/precision이 가장 좋았다. 씨앗 태그(seed_tags.json)도 같은 방식으로 만든다.
     */
    fun embedTag(context: Context, ko: String, en: String): FloatArray {
        val koEmb = embedText(context, ko)
        if (en.isBlank() || en.equals(ko, ignoreCase = true)) return koEmb
        val enEmb = embedText(context, en)
        return l2Normalize(FloatArray(koEmb.size) { koEmb[it] + enEmb[it] })
    }
}

/** 두 벡터가 이미 L2-정규화돼 있다는 전제 하의 코사인 유사도(= 내적). */
internal fun cosineSimilarityOfNormalized(a: FloatArray, b: FloatArray): Float {
    var dot = 0f
    for (i in a.indices) dot += a[i] * b[i]
    return dot
}

internal fun l2Normalize(v: FloatArray): FloatArray {
    var sumSq = 0f
    for (x in v) sumSq += x * x
    val norm = sqrt(sumSq)
    if (norm == 0f) return v.copyOf()
    return FloatArray(v.size) { v[it] / norm }
}

/**
 * SigLIP 2 이미지 전처리(순수 로직, JVM 테스트 가능): ARGB 픽셀을 [size]x[size]로 그대로 리사이즈
 * (크롭 없음) → R,G,B 순서 NCHW → pixel*(2/255)-1.
 *
 * 리사이즈는 Bitmap.createScaledBitmap(축소 시 앤티앨리어싱 없는 2x2 샘플링) 대신 파이썬 검증에 쓴
 * PIL `Image.resize(BILINEAR)`과 같은 방식(축소 배율만큼 넓힌 삼각 필터, 가로→세로 2패스, 패스마다
 * 0~255 반올림)을 직접 구현했다 — 교차검증 기준값(chelsea·"고양이 사진" 내적 0.1510)을 맞추기 위함.
 * RGB/BGR이 뒤바뀌면 유사도가 0.94~0.95로 떨어지므로 채널 순서를 바꾸지 말 것.
 */
internal fun siglipPreprocess(argb: IntArray, width: Int, height: Int, size: Int): FloatArray {
    val plane = size * size
    val out = FloatArray(3 * plane)
    val channels = arrayOf(
        IntArray(width * height) { (argb[it] shr 16) and 0xFF },
        IntArray(width * height) { (argb[it] shr 8) and 0xFF },
        IntArray(width * height) { argb[it] and 0xFF }
    )
    val hCoeffs = pilBilinearCoefficients(width, size)
    val vCoeffs = pilBilinearCoefficients(height, size)
    for ((c, src) in channels.withIndex()) {
        // 가로 패스: width x height → size x height
        val tmp = IntArray(size * height)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until size) {
                val (start, weights) = hCoeffs[x]
                var acc = 0.0
                for (k in weights.indices) acc += src[row + start + k] * weights[k]
                tmp[y * size + x] = clampRound(acc)
            }
        }
        // 세로 패스: size x height → size x size
        val base = c * plane
        for (y in 0 until size) {
            val (start, weights) = vCoeffs[y]
            for (x in 0 until size) {
                var acc = 0.0
                for (k in weights.indices) acc += tmp[(start + k) * size + x] * weights[k]
                out[base + y * size + x] = clampRound(acc) * (2f / 255f) - 1f
            }
        }
    }
    return out
}

private fun clampRound(v: Double): Int = min(255, max(0, Math.floor(v + 0.5).toInt()))

/** PIL `precompute_coeffs`(bilinear, support=1)와 같은 방식의 1차원 리샘플링 계수(시작 인덱스, 정규화된 가중치). */
internal fun pilBilinearCoefficients(inSize: Int, outSize: Int): Array<Pair<Int, DoubleArray>> {
    val scale = inSize.toDouble() / outSize
    val filterScale = max(scale, 1.0)
    val support = 1.0 * filterScale
    return Array(outSize) { x ->
        val center = (x + 0.5) * scale
        val ss = 1.0 / filterScale
        val xmin = max((center - support + 0.5).toInt(), 0)
        val xmax = min((center + support + 0.5).toInt(), inSize) - xmin
        val w = DoubleArray(xmax) { k ->
            val t = abs((k + xmin - center + 0.5) * ss)
            if (t < 1.0) 1.0 - t else 0.0
        }
        val total = w.sum()
        if (total != 0.0) for (k in w.indices) w[k] /= total
        xmin to w
    }
}
