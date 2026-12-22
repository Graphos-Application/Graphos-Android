# Graphos 커스텀 한국어 SigLIP 2 ONNX 모델 가이드 (Android용)

기존 `mobileclip` 및 구형 v3 Base-256을 대체하는 **Graphos v8 Student Base-384 (W8A32 MatMulNBits INT8 ONNX + FP16 Token Embedding)** 모델입니다. iOS v8 세대와 동일한 Cross-Modal 지식 증류(Teacher SO400M-384 → Student Base-384) + Hard Negative Mining + 문서/스크린샷 분리 학습이 적용되었습니다.

- **검증 정확도 (v8 통합 벤치마크 · 실사용 아이폰 577장 앨범)**:
  - Master Score **`88.085`** (`XM3600 R@1 68.03%` / `R@10 94.14%`, `P100 R@5 99.76%`, `EvalNR S@5 81.79%`, `Doc Top-5 0.0%`)
  - 실사용 577장 앨범(31개 쿼리): `nDCG@10 89.5%`, `mAP 85.9%`, `P@1 96.0%`, `Tier-1 정밀도 93.9%`, `정답-오답 분리 마진 +0.0602` (구 v3 대비 `+67%`)

---

## 추가된 파일 3개 (+ 본 가이드)

> 2026-12-22: iOS와 동일한 v8 세대(`graphos_v8_student_base384_pruned_fp16`)로 업그레이드(`app/src/main/assets/graphos/`, LFS 추적 유지). 앱 코드는 `GraphosEngine.kt`/`GraphosTokenizer.kt`.
1. `graphos_image_encoder_int8.onnx` (`96.76 MB`, W8A32 8-bit MatMulNBits · PyTorch 대비 코사인 유사도 **`0.999924`**, Git LFS)
2. `graphos_text_encoder_int8.onnx` (`206.51 MB`, FP16 Embedding + W8A32 8-bit MatMulNBits · PyTorch 대비 코사인 유사도 **`0.999993`**, Git LFS)
3. `graphos_tokenizer.json` (`4.71 MB`, iOS v8과 100% 공용)

> ⚠️ 2026-12-15 확인: `onnxruntime` 1.22.0에서는 두 모델 모두 x86_64(에뮬레이터)에서 `MatMulNBits ... Only 4b quantization is supported for unpacked compute`로 실행 실패한다(bits=8, block_size=128). 앱은 1.23.2로 올렸다(1.23.0/1.23.2/1.24.1 정상, 1.29와 결과 동일).

---

## 입출력 텐서 스펙 (`onnxruntime-android`)

### 1) 이미지 인코더 (`graphos_image_encoder_int8.onnx`)
- **입력**: `pixel_values` — `float32`, shape `[1, 3, 384, 384]` (NCHW, RGB)
- **전처리 (SigLIP 2 표준)**:
  - `384 × 384` 리사이즈 (RGB)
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
