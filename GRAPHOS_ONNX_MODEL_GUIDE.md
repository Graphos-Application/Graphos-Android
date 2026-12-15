# Graphos 커스텀 한국어 SigLIP 2 ONNX 모델 가이드 (Android용)

기존 `mobileclip` 대신 한국어 사진 138,900장 / 110만 (이미지, 한국어 문장) 쌍으로 파인튜닝 + Hard Negative Mining 완료한 **Graphos SigLIP 2 Base-256 (INT8 ONNX)** 모델입니다.

- **검증 정확도 (1,500장 격리 평가셋 · INT8)**:
  - 실사용 100장 풀: **`R@5 99.22%` · `R@10 99.76%`** (50장 풀 **`R@5 99.60%`**)
  - 1,500장 전체 풀: `R@5 85.60%` · `R@10 92.13%` · `R@20 96.53%` (Non-Receipt `R@20 97.72%`)

---

## 추가된 파일 3개 (+ 본 가이드)

> 2026-12-15: 앱 연결 시 `app/src/main/assets/graphos/`로 옮김(LFS 추적 유지). 앱 코드는 `GraphosEngine.kt`/`GraphosTokenizer.kt`.
1. `graphos_image_encoder_int8.onnx` (`95.8 MB`, W8A32 8-bit · PyTorch 대비 코사인 유사도 **`0.999895`**, Git LFS)
2. `graphos_text_encoder_int8.onnx` (`206.4 MB`, FP16 Embedding + W8A32 8-bit · PyTorch 대비 코사인 유사도 **`0.999924`**, Git LFS)
3. `graphos_tokenizer.json` (`4.71 MB`, iOS와 100% 공용)

> ⚠️ 2026-12-15 확인: `onnxruntime` 1.22.0에서는 두 모델 모두 x86_64(에뮬레이터)에서 `MatMulNBits ... Only 4b quantization is supported for unpacked compute`로 실행 실패한다(bits=8, block_size=128). 앱은 1.23.2로 올렸다(1.23.0/1.23.2/1.24.1 정상, 1.29와 결과 동일).

---

## 입출력 텐서 스펙 (`onnxruntime-android`)

### 1) 이미지 인코더 (`graphos_image_encoder_int8.onnx`)
- **입력**: `pixel_values` — `float32`, shape `[1, 3, 256, 256]` (NCHW, RGB)
- **전처리 (SigLIP 2 표준)**:
  - `256 × 256` 리사이즈 (RGB)
  - 각 픽셀 `0..255` → `(pixel / 255.0f - 0.5f) / 0.5f` = `pixel * (2.0f / 255.0f) - 1.0f` (`[-1.0, 1.0]`)
- **출력**: `embedding` — `float32`, shape `[1, 768]` (이미 L2 정규화 완료)

### 2) 텍스트 인코더 (`graphos_text_encoder_int8.onnx`)
- **입력**: `input_ids` — `int64`, shape `[1, 64]`
- **출력**: `embedding` — `float32`, shape `[1, 768]` (이미 L2 정규화 완료)
- **토크나이징 (`graphos_tokenizer.json` — Gemma SentencePiece BPE)**:
  1. 공백 `" "` → `"▁"` (`\u2581`) 치환 *(선행 공백 없음, 대소문자 유지)*
  2. 문자 단위 분해 (`vocab`에 없는 문자는 UTF-8 바이트 `<0xXX>`로 폴백)
  3. `merges` 순서대로 최우선 인접 쌍 반복 병합 → `vocab[token]` ID 조회
  4. 최대 63토큰 자르기 → 끝에 `eos_id` 부착 → 길이 64까지 `pad_id` 우측 패딩
  *(iOS 레포 `Graphos_Service/CoreML/GraphosBPETokenizer.swift`에 100줄 참조 구현 있음)*

### 3) 유사도 계산
- 두 출력 `embedding` 모두 L2 정규화 벡터이므로 **단순 내적(`dot(imgEmb, txtEmb)`) = 코사인 유사도**입니다.
- 권장 임계값(SigLIP 2 분포): `max(0.05f, maxScore - 0.09f)` 이상을 상위 순으로 반환 (+ ML Kit OCR 텍스트 일치 가산점 결합 시 영수증·기프티콘·문서 검색까지 완벽 대응).
