/*
 * 파일 목적: 친구·피드 API 의 요청·응답 모양.
 */
package com.praylist.server.friend

import com.praylist.server.prayer.PrayerResponse
import com.praylist.server.user.User
import jakarta.validation.constraints.NotBlank
import java.time.Instant
import java.util.UUID

/** 나와 어떤 사람의 관계. 검색 결과에 어떤 버튼을 보일지 정한다. */
enum class Relation {
    /** 나 자신. */
    SELF,

    /** 아무 관계 없음 → "친구 신청". */
    NONE,

    /** 내가 신청해 둔 상태 → "신청됨". */
    OUTGOING,

    /** 상대가 나에게 신청 → "수락". */
    INCOMING,

    /** 친구. */
    FRIENDS,

    /** 내가 차단한 사람 → "차단 해제". (상대가 나를 차단한 경우는 검색 자체가 404.) */
    BLOCKED,
}

/**
 * 사람 한 명의 공개 정보.
 *
 * @property id 사용자 UUID.
 * @property handle @아이디.
 * @property displayName 닉네임.
 * @property avatarUrl 프로필 사진.
 */
data class UserSummary(
    val id: UUID,
    val handle: String,
    val displayName: String,
    val avatarUrl: String?,
) {
    /** 변환. */
    companion object {
        /**
         * @param user 엔티티.
         * @return 요약.
         */
        fun from(user: User) = UserSummary(requireNotNull(user.id), user.handle, user.displayName, user.avatarUrl)
    }
}

/**
 * 아이디 검색 결과.
 *
 * @property user 찾은 사람.
 * @property relation 나와의 관계.
 * @property requestId 관계 행 ID(수락·취소할 때 쓴다). NONE·SELF 면 null.
 */
data class UserSearchResponse(
    val user: UserSummary,
    val relation: Relation,
    val requestId: UUID?,
)

/**
 * 친구 신청 요청.
 *
 * @property handle 신청할 상대의 @아이디.
 */
data class FriendRequestBody(
    @field:NotBlank
    val handle: String,
)

/**
 * 친구 신청 한 건(받은 것·보낸 것 공용).
 *
 * @property id 관계 행 ID.
 * @property user 상대.
 * @property incoming 내가 받은 신청이면 true, 내가 보낸 것이면 false.
 * @property createdAt 신청 시각.
 */
data class FriendRequestResponse(
    val id: UUID,
    val user: UserSummary,
    val incoming: Boolean,
    val createdAt: Instant,
)

/**
 * 친구 한 명.
 *
 * @property user 친구.
 * @property since 친구가 된 시각.
 */
data class FriendResponse(
    val user: UserSummary,
    val since: Instant,
)

/**
 * 친구 피드 한 줄: 친구의 공개 기도제목.
 *
 * @property prayer 기도제목(체크 집계는 내 것이 아니라 비어 있다).
 * @property owner 주인.
 * @property coPraying 내가 이미 함께 기도 중(사본이 있음)인지.
 */
data class FeedItemResponse(
    val prayer: PrayerResponse,
    val owner: UserSummary,
    val coPraying: Boolean,
)
