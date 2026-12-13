/*
 * 파일 목적: 알림·푸시 토큰 API 의 요청·응답 모양.
 */
package com.praylist.server.notification

import com.praylist.server.friend.UserSummary
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * 알림 한 줄.
 *
 * @property id 알림 ID.
 * @property kind 종류.
 * @property actor 일으킨 사람(탈퇴했으면 null).
 * @property prayerId 탭하면 열 기도제목(없을 수 있음).
 * @property body 문구.
 * @property read 읽었는지.
 * @property createdAt 시각.
 */
data class NotificationResponse(
    val id: UUID,
    val kind: NotificationKind,
    val actor: UserSummary?,
    val prayerId: UUID?,
    val body: String,
    val read: Boolean,
    val createdAt: Instant,
)

/**
 * 알림 목록 응답.
 *
 * @property items 최신순 최대 50개.
 * @property unreadCount 안 읽은 개수(배지).
 */
data class NotificationListResponse(
    val items: List<NotificationResponse>,
    val unreadCount: Long,
)

/**
 * 푸시 토큰 등록 요청.
 *
 * @property token FCM 등록 토큰.
 */
data class PushTokenRequest(
    @field:NotBlank
    @field:Size(max = 255)
    val token: String,
)
