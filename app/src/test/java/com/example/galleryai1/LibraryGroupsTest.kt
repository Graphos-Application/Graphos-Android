package com.example.galleryai1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 하단 탭 "앨범"/"컬렉션"의 묶음 로직([buildAlbums], [buildCollections]). */
class LibraryGroupsTest {

    @Test
    fun `컬렉션 - 같은 한글명 태그는 합치고 신뢰도 높은 사진이 표지`() {
        val rows = listOf(
            TaggedPhotoRow("p1", "음식", 0.2f),
            TaggedPhotoRow("p2", "음식", 0.9f),
            TaggedPhotoRow("p3", "음식", 0.5f), // 영문명이 다른 같은 한글 태그였다고 가정
            TaggedPhotoRow("p2", "음식", 0.3f), // 같은 사진 중복은 한 번만, 최고 신뢰도로
            TaggedPhotoRow("p1", "꽃", 0.4f),
            TaggedPhotoRow("p4", "꽃", 0.6f)
        )
        val result = buildCollections(rows, setOf("p1", "p2", "p3", "p4"))
        assertEquals(listOf("음식", "꽃"), result.map { it.title })
        assertEquals(listOf("p2", "p3", "p1"), result[0].photoUris)
        assertEquals("p2", result[0].coverUri)
    }

    @Test
    fun `컬렉션 - 삭제된 사진은 빼고 한 장짜리 태그는 숨긴다`() {
        val rows = listOf(
            TaggedPhotoRow("p1", "바다", 0.5f),
            TaggedPhotoRow("gone", "바다", 0.9f),
            TaggedPhotoRow("p1", "하늘", 0.5f),
            TaggedPhotoRow("p2", "하늘", 0.5f)
        )
        val result = buildCollections(rows, setOf("p1", "p2"))
        assertEquals(listOf("하늘"), result.map { it.title })
    }

    @Test
    fun `컬렉션 - 사진 수가 같으면 이름순`() {
        val rows = listOf(
            TaggedPhotoRow("a", "나무", 1f), TaggedPhotoRow("b", "나무", 1f),
            TaggedPhotoRow("c", "가방", 1f), TaggedPhotoRow("d", "가방", 1f)
        )
        assertEquals(listOf("가방", "나무"), buildCollections(rows, setOf("a", "b", "c", "d")).map { it.title })
    }

    @Test
    fun `컬렉션 - 사진 구성이 똑같은 태그는 하나만 남긴다`() {
        val rows = listOf("꽃잎", "꽃").flatMap { tag ->
            listOf(TaggedPhotoRow("a", tag, if (tag == "꽃") 0.9f else 0.5f), TaggedPhotoRow("b", tag, 0.7f))
        }
        assertEquals(listOf("꽃"), buildCollections(rows, setOf("a", "b")).map { it.title })
    }

    @Test
    fun `앨범 - 사진이 없으면 빈 목록`() {
        assertTrue(buildAlbums(emptyList()).isEmpty())
    }
}
