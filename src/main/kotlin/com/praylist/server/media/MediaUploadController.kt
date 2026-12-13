/*
 * 파일 목적: local 저장소 모드에서 파일 본문을 받는 엔드포인트. R2 모드에서는 쓰이지 않는다(앱이 R2 에 직접 올린다).
 *
 * 인증은 JWT 가 아니라 URL 의 서명(exp, sig)으로 한다. 티켓을 발급받은 사람만 그 URL 을 알고, 30분 뒤 만료된다.
 * 그래서 SecurityConfig 가 이 경로의 PUT 을 permitAll 로 열어 둔다.
 */
package com.praylist.server.media

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

/**
 * local 모드 업로드 수신.
 *
 * @param storage 저장소. local 이 아니면 이 엔드포인트는 404 를 돌려준다.
 * @param service pending 행 조회·ready 처리.
 */
@RestController
@Tag(name = "Media", description = "기도제목 사진·영상 첨부 (두 단계 업로드)")
class MediaUploadController(
    private val storage: MediaStorage,
    private val service: MediaService,
) {
    /**
     * @param mediaId 티켓의 행 ID.
     * @param exp 만료(epoch 초).
     * @param sig 서명.
     * @param request 본문(파일) 과 Content-Type/Content-Length 헤더.
     */
    @Operation(summary = "파일 업로드(local 모드 전용)", description = "티켓의 uploadUrl 이 가리키는 곳. 앱이 직접 쓸 일은 없다.")
    @PutMapping("/api/v1/media/upload/{mediaId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun upload(
        @PathVariable mediaId: UUID,
        @RequestParam exp: Long,
        @RequestParam sig: String,
        request: HttpServletRequest,
    ) {
        val contentType =
            request.contentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase() ?: ""
        val length = request.contentLengthLong
        val local = storage as? LocalMediaStorage
        val media = service.pending(mediaId)
        val rejection =
            when {
                local == null || media == null -> HttpStatus.NOT_FOUND to "local 모드가 아니거나 티켓이 없다"
                // 서명은 (행, 타입, 크기, 만료) 를 묶어 만들었으므로 하나라도 다르면 맞지 않는다.
                !local.verifyUpload(mediaId.toString(), contentType, length, exp, sig) ->
                    HttpStatus.FORBIDDEN to "업로드 주소가 유효하지 않거나 만료됐다"
                contentType != media.contentType || length != media.sizeBytes ->
                    HttpStatus.BAD_REQUEST to "Content-Type 또는 크기가 티켓과 다르다"
                else -> null
            }
        if (rejection != null) throw ResponseStatusException(rejection.first, rejection.second)
        requireNotNull(local).store(requireNotNull(media).storageKey, request.inputStream)
        if (!local.exists(media.storageKey, media.sizeBytes)) {
            // 본문이 Content-Length 보다 짧게 끊겼다. 반쪽 파일은 지우고 pending 으로 남겨 다시 올릴 수 있게 한다.
            local.delete(media.storageKey)
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "본문 크기가 Content-Length 와 다르다")
        }
        service.markReady(mediaId)
    }
}
