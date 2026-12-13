/*
 * 파일 목적: 차단·신고 REST API. 스토어 정책(사용자 생성 콘텐츠 앱은 신고·차단 수단 필수)을 만족시키는 최소 집합.
 */
package com.praylist.server.safety

import com.praylist.server.auth.userId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.util.UUID

/**
 * 차단·신고 컨트롤러.
 *
 * @param blockService 차단 규칙.
 * @param reports 신고 저장소.
 * @param clock 시각.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Safety", description = "차단·신고")
class SafetyController(
    private val blockService: BlockService,
    private val reports: ReportRepository,
    private val clock: Clock,
) {
    /**
     * @param jwt 나.
     * @param body 차단할 사람.
     */
    @Operation(summary = "차단", description = "서로 보이지 않게 되고, 친구 관계·함께 기도 연결이 끊긴다. 이미 차단했어도 204.")
    @ApiResponse(responseCode = "204", description = "차단됨")
    @ApiResponse(responseCode = "400", description = "나 자신")
    @PostMapping("/blocks")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun block(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody body: BlockRequest,
    ) = blockService.block(jwt.userId(), body.userId)

    /**
     * @param jwt 나.
     * @param userId 차단 풀 사람.
     */
    @Operation(summary = "차단 해제", description = "친구 관계는 돌아오지 않는다(다시 신청해야 함). 없어도 204.")
    @DeleteMapping("/blocks/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unblock(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable userId: UUID,
    ) = blockService.unblock(jwt.userId(), userId)

    /**
     * @param jwt 나.
     * @return 내가 차단한 사람들.
     */
    @Operation(summary = "차단 목록")
    @GetMapping("/blocks")
    fun list(
        @AuthenticationPrincipal jwt: Jwt,
    ): List<BlockedUserResponse> = blockService.list(jwt.userId())

    /**
     * @param jwt 나.
     * @param body 신고 내용.
     */
    @Operation(summary = "신고", description = "사람·기도제목·댓글을 신고한다. 운영자가 검토한다. 자기 자신은 신고할 수 없다.")
    @ApiResponse(responseCode = "201", description = "접수됨")
    @PostMapping("/reports")
    @ResponseStatus(HttpStatus.CREATED)
    fun report(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody body: ReportRequest,
    ) {
        val me = jwt.userId()
        if (me == body.targetUserId) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "나 자신은 신고할 수 없다")
        reports.save(
            Report(
                reporterId = me,
                targetUserId = body.targetUserId,
                prayerId = body.prayerId,
                commentId = body.commentId,
                reason = body.reason,
                detail = body.detail?.trim()?.ifEmpty { null },
                createdAt = clock.instant(),
            ),
        )
    }
}
