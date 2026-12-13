/*
 * 파일 목적: 차단·신고 API 의 요청·응답 모양.
 */
package com.praylist.server.safety

import com.praylist.server.friend.UserSummary
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * 차단 요청.
 *
 * @property userId 차단할 사람.
 */
data class BlockRequest(
    @field:NotNull
    val userId: UUID,
)

/**
 * 내가 차단한 사람 한 명.
 *
 * @property user 사람.
 * @property since 차단 시각.
 */
data class BlockedUserResponse(
    val user: UserSummary,
    val since: Instant,
)

/**
 * 신고 요청. 사람·기도제목·댓글 중 무엇을 신고하든 대상 사람(targetUserId)은 꼭 넣는다.
 *
 * @property targetUserId 신고 대상 사람.
 * @property prayerId 기도제목 신고면 그 ID.
 * @property commentId 댓글 신고면 그 ID.
 * @property reason 사유.
 * @property detail 설명(선택, 500자 이하).
 */
data class ReportRequest(
    @field:NotNull
    val targetUserId: UUID,
    val prayerId: UUID? = null,
    val commentId: UUID? = null,
    @field:NotNull
    val reason: ReportReason,
    @field:Size(max = 500)
    val detail: String? = null,
)
