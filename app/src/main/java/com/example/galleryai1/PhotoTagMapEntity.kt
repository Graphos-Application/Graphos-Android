package com.example.galleryai1

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** [PhotoTagMapEntity.source]: 이 태그가 어디서 왔는지 — AI가 자동으로 붙였는지, 사용자가 직접 추가했는지. */
object TagSource {
    const val AI = "AI"
    const val USER = "USER"

    /**
     * 사용자가 "이 AI 태그는 틀렸다"고 지운 표시. 행을 그냥 지우면 다음 재분석(TAGGING_VERSION 상향,
     * 태깅 모델 교체 등) 때 같은 오답이 다시 붙으므로, AI 행을 이 값으로 바꿔 남겨둔다 — 재분석은
     * 이 태그를 건너뛰고, Tier1 검색([PhotoTagMapDao.findPhotoUrisByTagTerms])도 이 행을 무시한다.
     * (부수 효과로, 직접 학습시키는 태깅 모델의 "오답 사례" 데이터로도 쓸 수 있다.)
     * 주의: DAO 쿼리 안에 문자열 리터럴 'REJECTED'로도 쓰이므로 값을 바꾸면 같이 바꿀 것.
     */
    const val REJECTED = "REJECTED"
}

/**
 * setting.md 기획서의 `PhotoTagMap` 테이블(사진 M : 태그 N 매핑). [confidence]는 기획서 그대로다.
 *
 * [source] 컬럼은 기획서엔 없지만 추가했다 — 기존 `LabelStore`가 "사용자가 직접 붙인 라벨"과
 * "AI가 자동으로 붙인 라벨"을 구분해서 관리했던 것(AI 라벨은 라벨 편집 다이얼로그에서 읽기 전용으로만
 * 보여주고, 사용자가 지우거나 새로 추가하는 건 사용자 라벨뿐)과 같은 이유다. 이 구분이 없으면
 * 사용자가 편집 다이얼로그를 열 때마다 AI 자동 태그까지 지울 수 있는 것처럼 보여서 혼란스럽다.
 */
@Entity(
    tableName = "photo_tag_map",
    primaryKeys = ["photoUri", "tagId"],
    indices = [Index(value = ["tagId"])],
    foreignKeys = [
        ForeignKey(
            entity = PhotoAlbumEntity::class,
            parentColumns = ["photoUri"],
            childColumns = ["photoUri"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TagMasterEntity::class,
            parentColumns = ["tagId"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class PhotoTagMapEntity(
    @ColumnInfo(name = "photoUri")
    val photoUri: String,

    @ColumnInfo(name = "tagId")
    val tagId: Long,

    @ColumnInfo(name = "confidence")
    val confidence: Float,

    @ColumnInfo(name = "source")
    val source: String
)
