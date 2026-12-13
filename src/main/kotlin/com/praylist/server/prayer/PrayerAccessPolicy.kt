/*
 * 파일 목적: "이 사람이 이 기도제목을 봐도 되는가 / 고쳐도 되는가"를 한곳에서 판정한다. (기획서 06 "권한 검사")
 *
 * 이 파일이 존재하는 이유:
 *  - 기도제목은 매우 사적인 데이터다. 권한 규칙이 컨트롤러·서비스 여기저기에 흩어지면 하나만 빠져도 남의 기도가 샌다.
 *    규칙을 이 클래스에 모으고 단위 테스트로 전부 고정한다.
 *  - 남의 비공개 기도제목은 403이 아니라 404 로 답한다. "존재하지만 권한이 없다"는 사실조차 알려 주지 않기 위해서다.
 *  - 친구 관계 확인([FriendshipChecker])은 Sprint 3 에서 실제 구현이 들어온다. 지금은 "친구 없음"으로 동작한다.
 */
package com.praylist.server.prayer

import org.springframework.stereotype.Component
import java.util.UUID

/** 두 사용자가 서로 수락한 친구인지 알려 주는 창구. Sprint 3 의 친구 모듈이 실제 구현을 제공한다. */
fun interface FriendshipChecker {
    /**
     * @param a 사용자.
     * @param b 다른 사용자.
     * @return 서로 수락한 친구면 true.
     */
    fun areFriends(a: UUID, b: UUID): Boolean
}

/**
 * 기도제목 접근 규칙.
 *
 * | 동작 | 허용 조건 |
 * |---|---|
 * | 조회 | 주인이거나, 공개 범위가 friends 이고 주인과 친구이거나, 공개 범위가 public |
 * | 수정·삭제·응답 처리·체크 | 주인만 |
 *
 * 소프트 삭제된 기도제목은 주인에게도 보이지 않는다(목록·상세 모두 404).
 *
 * @param friendshipChecker 친구 관계 확인. Sprint 3 에서 친구 모듈이 빈을 등록하기 전에는 null 이며, 그때는 "친구 없음"으로 본다.
 *  (Spring 은 Kotlin 의 nullable 생성자 매개변수를 선택 의존성으로 취급한다.)
 */
@Component
class PrayerAccessPolicy(
    private val friendshipChecker: FriendshipChecker?,
) {
    /**
     * @param userId 요청한 사람.
     * @param prayer 대상.
     * @return 볼 수 있으면 true.
     */
    fun canView(userId: UUID, prayer: Prayer): Boolean {
        if (!prayer.isAlive) return false
        val ownerId = requireNotNull(prayer.owner.id)
        return when {
            ownerId == userId -> true
            prayer.visibility == PrayerVisibility.PUBLIC -> true
            prayer.visibility == PrayerVisibility.FRIENDS -> friendshipChecker?.areFriends(userId, ownerId) ?: false
            else -> false
        }
    }

    /**
     * @param userId 요청한 사람.
     * @param prayer 대상.
     * @return 고칠 수 있으면(주인이면) true.
     */
    fun canModify(userId: UUID, prayer: Prayer): Boolean = prayer.isAlive && prayer.owner.id == userId
}
