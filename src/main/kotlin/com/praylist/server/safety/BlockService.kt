/*
 * 파일 목적: 차단 규칙. 차단하면 (1) 서로 보이지 않고(PrayerAccessPolicy·검색·댓글), (2) 친구 관계가 끊기고,
 * (3) 함께 기도 연결이 풀린다. 차단 해제는 (1)만 되돌린다 — 친구는 다시 신청해야 한다.
 */
package com.praylist.server.safety

import com.praylist.server.friend.FriendshipRepository
import com.praylist.server.friend.UserSummary
import com.praylist.server.prayer.BlockChecker
import com.praylist.server.prayer.PrayerRepository
import com.praylist.server.user.UserRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.util.UUID

/**
 * 차단 서비스.
 *
 * @param blocks 차단 저장소.
 * @param friendships 차단 시 친구 행 삭제.
 * @param prayers 차단 시 함께 기도 연결 해제.
 * @param users 상대 확인.
 * @param clock 시각.
 */
@Service
class BlockService(
    private val blocks: BlockRepository,
    private val friendships: FriendshipRepository,
    private val prayers: PrayerRepository,
    private val users: UserRepository,
    private val clock: Clock,
) : BlockChecker {
    @Transactional(readOnly = true)
    override fun isBlocked(a: UUID, b: UUID): Boolean = blocks.existsBetween(a, b)

    /**
     * @param userId 나.
     * @param targetId 상대.
     * @return 내가 상대를 차단했는지(방향 있음).
     */
    @Transactional(readOnly = true)
    fun hasBlocked(userId: UUID, targetId: UUID): Boolean = blocks.findByBlockerIdAndBlockedId(userId, targetId) != null

    /**
     * @param userId 나.
     * @return 내가 차단했거나 나를 차단한 사람들의 ID. 목록(댓글 등)에서 걸러 낼 때 쓴다.
     */
    @Transactional(readOnly = true)
    fun relatedIds(userId: UUID): Set<UUID> = blocks.findAllRelatedUserIds(userId).toSet()

    /**
     * 차단한다. 이미 차단했으면 그대로(멱등). 친구였다면 끊고, 대기 중 신청도 지우고, 함께 기도 연결도 푼다.
     *
     * @param userId 나.
     * @param targetId 상대.
     * @throws ResponseStatusException 400(나 자신), 404(없는 사람).
     */
    @Transactional
    fun block(userId: UUID, targetId: UUID) {
        if (userId == targetId) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "나 자신은 차단할 수 없다")
        if (!users.existsById(targetId)) throw ResponseStatusException(HttpStatus.NOT_FOUND)
        if (blocks.findByBlockerIdAndBlockedId(userId, targetId) == null) {
            blocks.save(Block(userId, targetId, clock.instant()))
        }
        friendships.deleteAll(friendships.findBetween(userId, targetId))
        prayers.unlinkCoPrayersBetween(userId, targetId)
    }

    /**
     * 차단을 푼다. 없어도 조용히 끝낸다.
     *
     * @param userId 나.
     * @param targetId 상대.
     */
    @Transactional
    fun unblock(userId: UUID, targetId: UUID) {
        blocks.findByBlockerIdAndBlockedId(userId, targetId)?.let { blocks.delete(it) }
    }

    /**
     * @param userId 나.
     * @return 내가 차단한 사람들(최근 순).
     */
    @Transactional(readOnly = true)
    fun list(userId: UUID): List<BlockedUserResponse> =
        blocks.findAllByBlockerIdOrderByCreatedAtDesc(userId).mapNotNull { block ->
            users.findById(block.blockedId).orElse(null)?.let { BlockedUserResponse(UserSummary.from(it), block.createdAt) }
        }
}
