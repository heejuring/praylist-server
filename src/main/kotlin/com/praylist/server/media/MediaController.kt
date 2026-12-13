/*
 * 파일 목적: 사진·영상 첨부 REST API. 기도제목 아래 하위 자원(/api/v1/prayers/{id}/media)으로 둔다.
 */
package com.praylist.server.media

import com.praylist.server.auth.userId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * 미디어 컨트롤러.
 *
 * @param service 업무 규칙.
 */
@RestController
@RequestMapping("/api/v1/prayers/{prayerId}/media")
@Tag(name = "Media", description = "기도제목 사진·영상 첨부 (두 단계 업로드)")
class MediaController(
    private val service: MediaService,
) {
    /**
     * @param jwt 인증된 사용자.
     * @param prayerId 기도제목.
     * @param request 종류·MIME·크기.
     * @return 업로드 티켓(201).
     */
    @Operation(summary = "업로드 티켓 발급", description = "응답의 uploadUrl 에 파일을 같은 Content-Type 으로 PUT 한 뒤 complete 를 부른다. 주소는 30분 유효.")
    @ApiResponse(responseCode = "201", description = "티켓")
    @ApiResponse(responseCode = "400", description = "타입 불일치·크기 초과·개수 초과")
    @ApiResponse(responseCode = "404", description = "기도제목이 없거나 내 것이 아님")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun createUpload(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable prayerId: UUID,
        @Valid @RequestBody request: CreateUploadRequest,
    ): UploadTicketResponse = service.createUpload(jwt.userId(), prayerId, request)

    /**
     * @param jwt 인증된 사용자.
     * @param prayerId 기도제목.
     * @param mediaId 티켓의 mediaId.
     * @return ready 가 된 미디어.
     */
    @Operation(summary = "업로드 완료", description = "저장소에 선언한 크기의 파일이 있으면 ready 로 바꾸고 응답에 실리기 시작한다.")
    @ApiResponse(responseCode = "200", description = "완료")
    @ApiResponse(responseCode = "409", description = "파일이 아직 저장소에 없음")
    @PostMapping("/{mediaId}/complete")
    fun complete(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable prayerId: UUID,
        @PathVariable mediaId: UUID,
    ): MediaResponse = service.complete(jwt.userId(), prayerId, mediaId)

    /**
     * @param jwt 인증된 사용자.
     * @param prayerId 기도제목.
     * @param mediaId 미디어.
     */
    @Operation(summary = "미디어 삭제", description = "행과 파일을 지운다. 없어도 204.")
    @ApiResponse(responseCode = "204", description = "삭제됨")
    @DeleteMapping("/{mediaId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable prayerId: UUID,
        @PathVariable mediaId: UUID,
    ) = service.delete(jwt.userId(), prayerId, mediaId)
}
