/*
 * 파일 목적: 댓글 API 의 요청·응답 모양.
 */
package com.praylist.server.comment

import com.praylist.server.friend.UserSummary
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * 댓글 작성 요청.
 *
 * @property body 내용(1~500자).
 * @property visibility 공개 범위. 기본은 모두에게.
 */
data class CreateCommentRequest(
    @field:NotBlank
    @field:Size(max = 500)
    val body: String,
    val visibility: CommentVisibility = CommentVisibility.EVERYONE,
)

/**
 * 댓글 응답.
 *
 * @property id 댓글 ID.
 * @property prayerId 기도제목.
 * @property author 작성자.
 * @property body 내용.
 * @property visibility 공개 범위.
 * @property createdAt 작성 시각.
 * @property mine 내가 쓴 댓글인지(삭제 버튼 표시).
 * @property deletable 내가 지울 수 있는지(내 댓글 또는 내 기도제목의 댓글).
 */
data class CommentResponse(
    val id: UUID,
    val prayerId: UUID,
    val author: UserSummary,
    val body: String,
    val visibility: CommentVisibility,
    val createdAt: Instant,
    val mine: Boolean,
    val deletable: Boolean,
)
