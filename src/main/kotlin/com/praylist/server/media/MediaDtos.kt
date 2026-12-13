/*
 * 파일 목적: 미디어 API 의 요청·응답 모양.
 */
package com.praylist.server.media

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.net.URI
import java.util.UUID

/**
 * "올릴게요" 요청.
 *
 * @property kind image | video.
 * @property contentType 파일 MIME(예: image/jpeg). kind 와 앞부분이 같아야 한다.
 * @property sizeBytes 파일 크기. 종류별 상한을 넘으면 400.
 */
data class CreateUploadRequest(
    val kind: MediaKind,
    @field:NotBlank
    @field:Size(max = 100)
    val contentType: String,
    @field:Positive
    val sizeBytes: Long,
)

/**
 * "올릴게요" 응답. 앱은 [uploadUrl] 에 파일을 PUT(Content-Type 동일) 한 뒤 complete 를 부른다.
 *
 * @property mediaId 만들어진 행.
 * @property uploadUrl 파일을 PUT 할 주소(30분 유효).
 */
data class UploadTicketResponse(
    val mediaId: UUID,
    val uploadUrl: URI,
)

/**
 * 기도제목 응답에 실리는 미디어 한 개.
 *
 * @property id 미디어 ID(삭제할 때 쓴다).
 * @property kind 종류.
 * @property url 보여 줄 때 쓰는 주소.
 * @property contentType MIME.
 * @property sizeBytes 크기.
 */
data class MediaResponse(
    val id: UUID,
    val kind: MediaKind,
    val url: URI,
    val contentType: String,
    val sizeBytes: Long,
)
