package com.example.galleryai1

/**
 * "앨범"/"컬렉션" 탭에 보여줄 카드 하나.
 * @property key 앨범이면 bucketId 문자열(전체는 [ALL_PHOTOS_KEY]), 컬렉션이면 태그 한글명
 * @property photoUris 카드를 눌렀을 때 보여줄 사진들(표시 순서대로)
 */
data class LibraryGroup(
    val key: String,
    val title: String,
    val photoUris: List<String>
) {
    val coverUri: String? get() = photoUris.firstOrNull()
    val count: Int get() = photoUris.size
}

const val ALL_PHOTOS_KEY = "__all__"

/** 컬렉션 계산용 DB 행(사진, 태그 한글명, 신뢰도). */
data class TaggedPhotoRow(val photoUri: String, val tagNameKo: String, val confidence: Float)

/**
 * 기기 폴더(MediaStore bucket)별 앨범. 맨 앞에 "모든 사진"을 두고(iOS 사진 앱의 "최근 항목"),
 * 나머지는 사진이 많은 앨범부터. 각 앨범 안의 순서는 입력 순서(최신순)를 유지해서 표지 = 최신 사진.
 * Android 의존 없는 순수 함수(프로젝트 컨벤션대로 top-level, JUnit 테스트).
 */
internal fun buildAlbums(photos: List<GalleryItem.Photo>): List<LibraryGroup> {
    if (photos.isEmpty()) return emptyList()
    val all = LibraryGroup(ALL_PHOTOS_KEY, "모든 사진", photos.map { it.uri.toString() })
    val buckets = photos.groupBy { it.bucketId }
        .map { (id, items) ->
            val name = items.first().bucketName.ifBlank { "기타" }
            LibraryGroup(id.toString(), name, items.map { it.uri.toString() })
        }
        .sortedWith(compareByDescending<LibraryGroup> { it.count }.thenBy { it.title })
    return listOf(all) + buckets
}

/**
 * AI/사용자 태그별 자동 컬렉션. 같은 한글명 태그는 하나로 합치고(영문 태그가 달라도 사용자에겐 같은
 * 이름으로 보이므로), 사진첩에 아직 실제로 있는 사진만 센다. 컬렉션 안에서는 신뢰도 높은 사진부터 →
 * 표지 = 그 태그가 가장 확실한 사진. 사진이 [minPhotos]장 미만인 태그는 뺀다(한 장짜리 모음은 의미가 적음).
 * 정렬: 사진 많은 순 → 이름순.
 */
internal fun buildCollections(
    rows: List<TaggedPhotoRow>,
    existingUris: Set<String>,
    minPhotos: Int = 2
): List<LibraryGroup> =
    rows.asSequence()
        .filter { it.photoUri in existingUris && it.tagNameKo.isNotBlank() }
        .groupBy { it.tagNameKo }
        .map { (name, items) ->
            val ordered = items
                .groupBy { it.photoUri }
                .map { (uri, r) -> uri to r.maxOf { it.confidence } }
                .sortedByDescending { it.second }
                .map { it.first }
            LibraryGroup(name, name, ordered)
        }
        .filter { it.count >= minPhotos }
        .sortedWith(compareByDescending<LibraryGroup> { it.count }.thenBy { it.title })
        // "꽃"/"꽃잎"처럼 비슷한 태그가 정확히 같은 사진들에 같이 붙으면 똑같은 카드가 두 번 나온다
        // (에뮬레이터에서 확인). 사진 구성이 완전히 같으면 앞의(이름순으로 먼저인) 하나만 남긴다.
        .distinctBy { it.photoUris.toSet() }
