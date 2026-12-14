package com.example.galleryai1

import android.net.Uri

sealed class GalleryItem{
    data class Header(val date: String, val location: String) : GalleryItem()
    // dateTakenMillis: "재작년에", "지난 여름" 같은 시간 표현 검색(DateExpressionParser)에 쓴다.
    // bucketId/bucketName: MediaStore가 사진을 넣어둔 폴더(카메라, 스크린샷 …) — "앨범" 탭에서 쓴다.
    data class Photo(
        val uri: Uri,
        val dateTakenMillis: Long,
        val bucketId: Long = 0,
        val bucketName: String = ""
    ) : GalleryItem()
}
