# GalleryAI1 (Graphos Android) — 현재 상태 요약

> 최종 갱신: 2026-12-22(v8 모델 평가·임계값 재선정). 이전: 2026-12-15(SigLIP 2 교체·부정문 수정). `PROJECT_NOTES.md`는 2026-09-05(ML Kit 체인 시절) 기록이라 구조 설명은 이 파일이 최신.
> iOS 쌍둥이 앱: https://github.com/Graphos-Application/Graphos-IOS (SwiftUI + Vision + Apple Intelligence)

## 구조
- Kotlin, XML 레이아웃, minSdk 26 / target 37, 패키지 `com.example.galleryai1`
- 빌드: PowerShell에서 `JAVA_HOME=D:\AndroidStudio\jbr` 후 `gradlew.bat` (Git Bash로 gradlew 직접 실행 금지)
- 태깅: `TagRepository.analyzePhotoBlocking()` = **Graphos 한국어 SigLIP 2**(제로샷, `GraphosEngine`) + YOLO11n(COCO) 하이브리드
  - 모델: `app/src/main/assets/graphos/`(v8 Student Base-384: 이미지 96.8MB·텍스트 206.5MB W8A32 INT8 ONNX, 384×384, Git LFS, APK 무압축) + `graphos_tokenizer.json`(→ `GraphosTokenizer.kt`, iOS v8과 같은 BPE)
  - 임베딩 768차원, 유사도 = 내적. 정답 점수가 0.12~0.20대(v8)라 임계값이 MobileCLIP과 완전히 다름
  - 제로샷 태깅: 절대 0.115 / 1위 대비 마진 0.035 / 사진당 최대 4개(v8 기준, `tools/simulate_tagging_thresholds.py`로 결정 — topK 3은 경계 태그 순위가 기기에서 뒤집혀 recall이 흔들려서 4 유지)
  - 태그 임베딩 = normalize(embed(한국어 태그명) + embed(영문명)) — 씨앗은 `tools/generate_graphos_seed_embeddings.py`로 `assets/graphos/seed_tags.json` 재생성
  - 첫 실행 때 모델을 filesDir/graphos로 복사하며 SHA-256 검증(`GraphosEngine.copyAssetVerified`), 모델 교체 시 해시 상수만 바꾸면 재복사
  - onnxruntime **1.23.2 이상 필수**(1.22.0은 8비트 MatMulNBits를 x86_64에서 실패)
  - **태깅 모델 교체 지점**: `GraphosEngine` + `TAGGING_VERSION`(현재 14, 올리면 전체 자동 재분석)
  - 모델 교체 시 태그 임베딩은 `ensureSeeded()`가 tagId를 유지한 채 UPDATE(사용자 라벨/REJECTED 보존), 차원이 다른 구 임베딩은 비교에서 건너뜀
  - 텍스트 인코더는 검색창을 열 때(`enterSearchMode`) 백그라운드로 미리 로드(`GraphosEngine.warmUpText`) — 첫 벡터 검색 3.4~4.1초 → 0.9초, 메모리 약 +280MB라 앱 시작 때는 안 올림
  - Tier2 벡터검색(`vectorSearch`)은 한국어 원문을 번역 없이 임베딩, 컷오프 max(0.12, 최고점−0.03)(v8에서 절대 하한 0.05→0.12 — 맞는 사진 없는 질의를 0장으로), 결과는 **유사도순** 표시(Tier1/제외 전용은 날짜순)
    - 가이드 권장 −0.09는 43장 중 42장이 통과해서 좁힘(정답과 잡음 차이가 보통 0.03~0.08)
  - MobileCLIP(`MobileClipEngine`/`ClipTokenizer`/`assets/mobileclip/`, tools의 `clip_embed.py`/`search_harness.py`)은 2026-12-15 삭제. 기존 설치 기기의 filesDir/mobileclip 사본은 `GraphosEngine`이 첫 로드 때 지움
- 저장: Room `gallery_ai.db` v3 — `photo_album` / `tag_master` / `photo_tag_map`(source: AI·USER·REJECTED) / `search_log`
  - v2→v3는 정식 Migration(태깅 캐시 보존). 스키마 바꿀 때 destructive fallback에 기대면 전체 재분석됨
  - `photo_album`의 기존 행은 반드시 `updateAnalysis()`(UPDATE)로 갱신. REPLACE upsert는 CASCADE로 USER/REJECTED 라벨을 지움

## 모델 교체 절차 (SigLIP 2 계열, 입출력 스펙이 같을 때)
현재 모델: tokenizer `model_version` = `graphos_v8_student_base384_pruned_fp16`(2026-12-22 v8 업그레이드 완료, iOS v8 동일 세대).
1. `app/src/main/assets/graphos/`의 onnx 2개(+토크나이저가 바뀌면 json) 교체 — LFS로 커밋
2. `GraphosEngine`의 `IMAGE_MODEL`/`TEXT_MODEL` 크기·SHA-256 상수 갱신(`sha256sum`, `git lfs ls-files -l`) — 안 바꾸면 첫 실행 때 검증 실패로 멈춤(의도된 동작)
3. `python tools/generate_graphos_seed_embeddings.py` — 씨앗 태그 임베딩 재생성
4. `python tools/simulate_tagging_thresholds.py --photos <사진> --db <기존 DB> --media-ids <목록>` → `TagRepository`의 태깅 임계값(SIMILARITY_THRESHOLD/RELATIVE_MARGIN/TOP_K) 재선정
5. `python tools/search_eval.py --photos <사진> -v` → 검색 Top-1/정밀도/대조군 비교, 필요하면 Tier2 컷오프(VECTOR_SEARCH_*) 조정
6. `TAGGING_VERSION` 올림(전체 재분석, 사용자 라벨/REJECTED는 보존됨)
7. 에뮬레이터에서 `--es debug_dot '고양이 사진'` 등으로 기기 점수 = 파이썬 점수인지 확인 후 `measure_tagging_accuracy.py`로 실측

기준값(v8, TAGGING_VERSION 15, 에뮬레이터 43장 실측): 태깅 recall 95.1% / precision 60.3% / F1 73.8%,
검색 Top-1 100%(18/18), 컷오프 정밀도 100%, 맞는 사진 없는 질의 0장(정답 최저점 0.141 vs 대조군 최고점 0.103).
성능(에뮬레이터 x86_64): 사진 1장 임베딩 중앙값 1.66초(+YOLO 0.12초, v3 대비 PC에서 약 1.8배), 벡터 검색 0.4~0.8초(검색창 미리 로드 시),
미리 로드 없이 첫 검색 5.4초, APK 414.6MB, PSS 최대 약 420MB(텍스트 인코더 로드 +290MB).
이전(v3 speed 모델): 태깅 95.1/65.8, 검색 컷오프 정밀도 87.5%, 대조군 평균 22.3장.
S24 실사진 600장(v8): 임베딩 중앙값 1.38초/장(600장 약 17분), 검색 0.11~0.13초(미리 로드 없이 첫 검색 1.1초), PSS 피크 약 563MB, 폰·파이썬 임베딩 코사인 0.9993~1.0.
FLOOR는 0.12로 결정(2026-12-22, 팀): 0.11이면 실사진에서 맞는 사진이 없는 질의(비행기 0.118, 생일 케이크 0.112)에도 결과가 나옴. 대신 1위 점수가 0.12 미만인 질의는 0장.
모델 비교는 `GRAPHOS_ASSETS=<구 모델 폴더> python tools/search_eval.py ...`처럼 같은 도구로(입력 크기는 토크나이저 json의 image_size를 따름).

## iOS 대비 기능 (2026-12-14 맞춤)
| iOS | Android |
|---|---|
| 첫 실행 라벨링 진행률 + 건너뛰기 | `MainActivity.startBackgroundTagging()` — 화면을 막지 않는 배너(n/전체, 건너뛰기), ⋯메뉴로 재시작 |
| 포함/제외 라벨 검색(LLM) | `splitExclusionQuery()` 규칙 기반("빼고/제외/말고/없는/없음/아닌…", "안·못 + 나온/보이는…", 강조부사 건너뜀, 아무도→사람) + 기존 Tier1/Tier2. 제외는 태그 기반 |
| 라벨 수동 편집(자동 라벨 포함) | 라벨 편집에서 AI 태그 ✕ → `REJECTED`로 기록, 재분석해도 안 붙음 |
| SearchLog + CSV(BOM) 내보내기 | `SearchLogManager` — 같은 CSV 형식, 다운로드 폴더 저장(⋯메뉴) |
| 상세: 아래로 끌어 닫기, 연필 버튼 | `DetailActivity.dispatchTouchEvent` + `btnEditTags` |
| 헤더 "보관함" | 헤더 "보관함 / 사진 N장" |

## 하단 탭 (2026-12-14, 기획서에 정의 없어 iOS 사진 앱 구성 참고)
- 사진: 날짜별 전체 그리드 + 검색(검색 버튼은 이 탭 첫 화면에서만)
- 앨범: MediaStore 폴더(bucket)별 + "모든 사진" — `buildAlbums()`
- 컬렉션: AI·사용자 태그별 자동 모음(REJECTED 제외, 2장 이상, 사진 구성이 같은 태그는 하나로) — `buildCollections()`
- 메뉴: 분석 현황/재시작, 검색 기록 CSV 내보내기, 앱 정보
- 전부 MainActivity 한 화면에서 RecyclerView 어댑터만 교체(`renderCurrentTab()`), 앨범/컬렉션 안으로 들어가면 `openedGroup`
- 뒤로가기 순서: 검색 종료 → 앨범/컬렉션 목록 → 사진 탭 → 앱 종료

## 아직 안 된 것
- iOS의 바코드→"barcode" 라벨(기프티콘 검색) 미이식 — 새 태깅 모델 결정 후 판단
- 제외 검색은 태그 기반이라, 사람이 보여도 "사람" 태그가 없는 사진(예: 우산 사이 작은 인물)은 제외되지 않음. SigLIP 2도 부정문은 이해 못 함("강아지 없는 사진" ≈ "강아지")
- Tier1(태그) 결과가 있으면 Tier2(벡터)를 안 돌림 — 태그가 틀리게 붙은 사진 1장만 나오는 경우 있음. 단 Tier1이 제외 후 0건이면 Tier2로 넘어감(`needsVectorFallback`, 2026-12-15)
- 맞는 사진이 아예 없는 질의는 v8 + 하한 0.12로 에뮬레이터·S24 실사진 모두 0장(비행기/생일 케이크/기린). 진짜 정답 점수가 0.12 밑이면 결과가 안 나올 수 있음

## 디버그 빌드 전용 검증 훅
- logcat `GraphosPerf`: 사진 1장 분석 시간(load/embed/yolo), `vectorSearch` 전체 시간
- `adb shell am start -f 0x20000000 -n com.example.galleryai1/.MainActivity --es debug_search '검색어'` → 실제 `performSearch` 실행, 결과가 logcat `GraphosSearch`
- `--es debug_dot '문장'` → 문장 임베딩과 모든 사진의 내적 상위 15개를 logcat으로(임계값 조정/교차검증용)
