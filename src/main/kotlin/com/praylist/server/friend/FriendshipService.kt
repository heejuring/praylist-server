/*
 * 파일 목적: 친구 관계의 업무 규칙 — 아이디 검색, 신청, 수락, 거절·취소, 끊기, 목록. PrayerAccessPolicy 가 묻는
 * "둘이 친구인가"(FriendshipChecker)도 여기서 답한다.
 *
 * 규칙(기획서 04 플로우 B, 05 기능 "친구"):
 *  - 1:1 상호 수락. 상대가 수락해야 친구다.
 *  - 서로 동시에 신청하면 두 번째 신청은 수락으로 처리한다(둘 다 원했으니까).
 *  - 친구를 끊으면 서로의 "함께 기도하기" 연결(source_prayer_id)을 끊는다. 사본 기도제목 자체는 각자에게 남는다.
 */
package com.praylist.server.friend

import com.praylist.server.notification.NotificationService
import com.praylist.server.prayer.FriendshipChecker
import com.praylist.server.prayer.PrayerRepository
import com.praylist.server.safety.BlockService
import com.praylist.server.user.User
import com.praylist.server.user.UserRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.util.UUID

/**
 * 친구 서비스.
 *
 * @param friendships 관계 저장소.
 * @param users 사용자 저장소.
 * @param prayers 기도제목(친구 끊을 때 연결 해제).
 * @param blockService 차단 관계 확인.
 * @param notificationService 신청·수락 알림.
 * @param clock 시각.
 */
@Service
class FriendshipService(
    private val friendships: FriendshipRepository,
    private val users: UserRepository,
    private val prayers: PrayerRepository,
    private val blockService: BlockService,
    private val notificationService: NotificationService,
    private val clock: Clock,
) : FriendshipChecker {
    @Transactional(readOnly = true)
    override fun areFriends(a: UUID, b: UUID): Boolean = friendships.findBetween(a, b).any { it.status == FriendshipStatus.ACCEPTED }

    /**
     * @param userId 나.
     * @return 친구 ID 목록(피드·권한용).
     */
    @Transactional(readOnly = true)
    fun friendIds(userId: UUID): List<UUID> = friendships.findAllInvolving(userId, FriendshipStatus.ACCEPTED).map { it.otherOf(userId) }

    /**
     * @아이디로 한 사람을 찾고 나와의 관계를 알려 준다.
     *
     * @param userId 나.
     * @param handle 찾을 아이디(@ 는 떼고, 대소문자 무관).
     * @return 결과. 없거나 탈퇴했으면 404.
     */
    @Transactional(readOnly = true)
    fun search(userId: UUID, handle: String): UserSearchResponse {
        val target = users.findByHandleIgnoreCase(handle.trim().removePrefix("@"))
        if (target == null || target.deletedAt != null) throw notFound()
        val targetId = requireNotNull(target.id)
        if (targetId == userId) return UserSearchResponse(UserSummary.from(target), Relation.SELF, null)
        // 내가 차단한 사람은 "차단 해제" 버튼을 위해 돌려주고, 나를 차단한 사람은 없는 것처럼 404.
        if (blockService.hasBlocked(userId, targetId)) return UserSearchResponse(UserSummary.from(target), Relation.BLOCKED, null)
        if (blockService.isBlocked(userId, targetId)) throw notFound()
        val row = friendships.findBetween(userId, targetId).maxByOrNull { it.status.ordinal }
        val relation =
            when {
                row == null -> Relation.NONE
                row.status == FriendshipStatus.ACCEPTED -> Relation.FRIENDS
                row.requesterId == userId -> Relation.OUTGOING
                else -> Relation.INCOMING
            }
        return UserSearchResponse(UserSummary.from(target), relation, row?.id)
    }

    /**
     * 친구 신청. 상대가 이미 나에게 신청해 뒀으면 바로 친구가 된다.
     *
     * @param userId 나.
     * @param handle 상대 아이디.
     * @return 만들어진(또는 수락된) 관계 행.
     * @throws ResponseStatusException 404(없음), 400(나 자신), 409(이미 신청·친구).
     */
    @Transactional
    fun request(userId: UUID, handle: String): FriendRequestResponse {
        val target = search(userId, handle)
        val problem =
            when (target.relation) {
                Relation.SELF -> HttpStatus.BAD_REQUEST to "나 자신에게는 신청할 수 없다"
                Relation.BLOCKED -> HttpStatus.FORBIDDEN to "차단한 사람에게는 신청할 수 없다"
                Relation.OUTGOING -> HttpStatus.CONFLICT to "이미 신청했다"
                Relation.FRIENDS -> HttpStatus.CONFLICT to "이미 친구다"
                else -> null
            }
        if (problem != null) throw ResponseStatusException(problem.first, problem.second)
        val now = clock.instant()
        val me = userOr404(userId)
        val row =
            if (target.relation == Relation.INCOMING) {
                // 상대가 먼저 신청해 뒀다 → 바로 친구. 상대에게는 "수락됐어요" 알림.
                notificationService.friendAccepted(target.user.id, me)
                friendships.findById(requireNotNull(target.requestId)).orElseThrow().apply {
                    status = FriendshipStatus.ACCEPTED
                    respondedAt = now
                }
            } else {
                notificationService.friendRequested(target.user.id, me)
                friendships.save(Friendship(userId, target.user.id, FriendshipStatus.PENDING, now, null))
            }
        return FriendRequestResponse(requireNotNull(row.id), target.user, incoming = false, createdAt = row.createdAt)
    }

    /**
     * 받은 신청을 수락한다. 내가 받은 pending 행이어야 한다.
     *
     * @param userId 나.
     * @param requestId 관계 행.
     * @return 친구가 된 상대.
     */
    @Transactional
    fun accept(userId: UUID, requestId: UUID): FriendResponse {
        val row = friendships.findById(requestId).orElse(null)
        if (row == null || row.addresseeId != userId || row.status != FriendshipStatus.PENDING) throw notFound()
        val now = clock.instant()
        row.status = FriendshipStatus.ACCEPTED
        row.respondedAt = now
        notificationService.friendAccepted(row.requesterId, userOr404(userId))
        return FriendResponse(summaryOf(row.requesterId), now)
    }

    /**
     * 받은 신청을 거절하거나 보낸 신청을 취소한다(행 삭제). 없어도 조용히 끝낸다.
     *
     * @param userId 나.
     * @param requestId 관계 행.
     */
    @Transactional
    fun decline(userId: UUID, requestId: UUID) {
        val row = friendships.findById(requestId).orElse(null) ?: return
        if (row.status != FriendshipStatus.PENDING || (row.requesterId != userId && row.addresseeId != userId)) return
        friendships.delete(row)
    }

    /**
     * 친구를 끊는다. 둘 사이의 "함께 기도하기" 연결도 끊는다(사본은 남고 원본 링크만 사라진다). 없어도 조용히 끝낸다.
     *
     * @param userId 나.
     * @param friendId 끊을 친구.
     */
    @Transactional
    fun unfriend(userId: UUID, friendId: UUID) {
        val rows = friendships.findBetween(userId, friendId).filter { it.status == FriendshipStatus.ACCEPTED }
        if (rows.isEmpty()) return
        friendships.deleteAll(rows)
        prayers.unlinkCoPrayersBetween(userId, friendId)
    }

    /**
     * @param userId 나.
     * @return 받은 신청(incoming=true) 과 보낸 신청(incoming=false). 최신순.
     */
    @Transactional(readOnly = true)
    fun pendingRequests(userId: UUID): List<FriendRequestResponse> =
        friendships
            .findAllInvolving(userId, FriendshipStatus.PENDING)
            .sortedByDescending { it.createdAt }
            .map { FriendRequestResponse(requireNotNull(it.id), summaryOf(it.otherOf(userId)), it.addresseeId == userId, it.createdAt) }

    /**
     * @param userId 나.
     * @return 친구 목록. 최근에 된 친구부터.
     */
    @Transactional(readOnly = true)
    fun friends(userId: UUID): List<FriendResponse> =
        friendships
            .findAllInvolving(userId, FriendshipStatus.ACCEPTED)
            .sortedByDescending { it.respondedAt }
            .map { FriendResponse(summaryOf(it.otherOf(userId)), requireNotNull(it.respondedAt)) }

    private fun summaryOf(userId: UUID): UserSummary = UserSummary.from(userOr404(userId))

    private fun userOr404(userId: UUID): User = users.findById(userId).orElseThrow { notFound() }

    private fun notFound() = ResponseStatusException(HttpStatus.NOT_FOUND)
}
