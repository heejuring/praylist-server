/*
 * 파일 목적: 댓글 REST API.
 */
package com.praylist.server.comment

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
import java.util.UUID

/**
 * 댓글 컨트롤러.
 *
 * @param service 댓글 규칙.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Comments", description = "기도제목 댓글")
class CommentController(
    private val service: CommentService,
) {
    /**
     * @param jwt 나.
     * @param prayerId 기도제목.
     * @return 내가 볼 수 있는 댓글들.
     */
    @Operation(summary = "댓글 목록", description = "기도제목을 볼 수 있어야 한다. '주인에게만' 댓글은 주인과 작성자만 본다.")
    @ApiResponse(responseCode = "404", description = "기도제목을 볼 수 없음")
    @GetMapping("/prayers/{prayerId}/comments")
    fun list(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable prayerId: UUID,
    ): List<CommentResponse> = service.list(jwt.userId(), prayerId)

    /**
     * @param jwt 나.
     * @param prayerId 기도제목.
     * @param body 내용.
     * @return 만들어진 댓글(201).
     */
    @Operation(summary = "댓글 작성", description = "기도제목 주인에게 알림이 간다(본인 제외).")
    @ApiResponse(responseCode = "201", description = "작성됨")
    @PostMapping("/prayers/{prayerId}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable prayerId: UUID,
        @Valid @RequestBody body: CreateCommentRequest,
    ): CommentResponse = service.create(jwt.userId(), prayerId, body)

    /**
     * @param jwt 나.
     * @param id 댓글.
     */
    @Operation(summary = "댓글 삭제", description = "작성자 본인 또는 기도제목 주인만. 없어도 204.")
    @ApiResponse(responseCode = "403", description = "권한 없음")
    @DeleteMapping("/comments/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
    ) = service.delete(jwt.userId(), id)
}
