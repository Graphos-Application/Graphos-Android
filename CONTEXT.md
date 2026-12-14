# GalleryAI1 (Graphos Android) — 현재 상태 요약

> 최종 갱신: 2026-12-14. `PROJECT_NOTES.md`는 2026-09-05(ML Kit 체인 시절) 기록이라 구조 설명은 이 파일이 최신.
> iOS 쌍둥이 앱: https://github.com/Graphos-Application/Graphos-IOS (SwiftUI + Vision + Apple Intelligence)

## 구조
- Kotlin, XML 레이아웃, minSdk 26 / target 37, 패키지 `com.example.galleryai1`
- 빌드: PowerShell에서 `JAVA_HOME=D:\AndroidStudio\jbr` 후 `gradlew.bat` (Git Bash로 gradlew 직접 실행 금지)
- 태깅: `TagRepository.analyzePhotoBlocking()` = MobileCLIP(제로샷) + YOLO11n(COCO) 하이브리드
  - **태깅 모델 교체 지점**: 위 함수 하나 + `TAGGING_VERSION`(올리면 전체 자동 재분석) + 모델 파일명 버전(`MODEL_ASSET_VERSION`)
  - Tier2 벡터검색(`vectorSearch`)은 CLIP 임베딩(photo_album.embedding)에 의존 — 분류기만 있는 모델로 바꾸면 Tier2 대안 필요
- 저장: Room `gallery_ai.db` v3 — `photo_album` / `tag_master` / `photo_tag_map`(source: AI·USER·REJECTED) / `search_log`
  - v2→v3는 정식 Migration(태깅 캐시 보존). 스키마 바꿀 때 destructive fallback에 기대면 전체 재분석됨
  - `photo_album`의 기존 행은 반드시 `updateAnalysis()`(UPDATE)로 갱신. REPLACE upsert는 CASCADE로 USER/REJECTED 라벨을 지움

## iOS 대비 기능 (2026-12-14 맞춤)
| iOS | Android |
|---|---|
| 첫 실행 라벨링 진행률 + 건너뛰기 | `MainActivity.startBackgroundTagging()` — 화면을 막지 않는 배너(n/전체, 건너뛰기), ⋯메뉴로 재시작 |
| 포함/제외 라벨 검색(LLM) | `splitExclusionQuery()` 규칙 기반("빼고/제외/말고/없는…") + 기존 Tier1/Tier2 |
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
- 제외 검색은 규칙 기반이라 "강아지가 안 나온" 같은 변형 표현은 못 잡음
