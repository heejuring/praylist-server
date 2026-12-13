/*
 * 파일 목적: 댓글 규칙 — 누가 볼 수 있고, 누가 지울 수 있는가.
 *
 *  - 댓글을 읽고 쓸 수 있는 사람 = 그 기도제목을 볼 수 있는 사람(PrayerAccessPolicy.canView).
 *  - owner_only 댓글은 기도제목 주인과 작성자만 본다.
 *  - 차단 관계(어느 방향이든)인 사람의 댓글은 서로에게 보이지 않는다.
 *  - 삭제는 작성자 본인 또는 기도제목 주인(내 기도제목에 달린 불쾌한 댓글을 치울 수 있어야 한다).
 *  - 새 댓글은 기도제목 주인에게 알림(작성자 본인 제외).
 */
package com.praylist.server.comment

import com.praylist.server.friend.UserSummary
import com.praylist.server.notification.NotificationService
import com.praylist.server.prayer.Prayer
import com.praylist.server.prayer.PrayerAccessPolicy
import com.praylist.server.prayer.PrayerRepository
import com.praylist.server.safety.BlockService
import com.praylist.server.user.UserRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.util.UUID

/**
 * 댓글 서비스.
 *
 * @param comments 댓글 저장소.
 * @param prayers 기도제목.
 * @param users 작성자 정보.
 * @param accessPolicy 볼 권한.
 * @param blockService 차단 필터.
 * @param notificationService 주인에게 알림.
 * @param clock 시각.
 */
@Service
class CommentService(
    private val comments: CommentRepository,
    private val prayers: PrayerRepository,
    private val users: UserRepository,
    private val accessPolicy: PrayerAccessPolicy,
    private val blockService: BlockService,
    private val notificationService: NotificationService,
    private val clock: Clock,
) {
    /**
     * @param userId 나.
     * @param prayerId 기도제목.
     * @return 내가 볼 수 있는 댓글들(오래된 순).
     */
    @Transactional(readOnly = true)
    fun list(userId: UUID, prayerId: UUID): List<CommentResponse> {
        val prayer = viewableOr404(userId, prayerId)
        val ownerId = requireNotNull(prayer.owner.id)
        val hidden = blockService.relatedIds(userId)
        val rows =
            comments.findAllByPrayerIdAndDeletedAtIsNullOrderByCreatedAtAsc(prayerId).filter { c ->
                val visible = c.visibility == CommentVisibility.EVERYONE || c.authorId == userId || ownerId == userId
                visible && c.authorId !in hidden
            }
        val authors = users.findAllById(rows.map { it.authorId }.distinct()).associateBy { requireNotNull(it.id) }
        return rows.mapNotNull { c -> authors[c.authorId]?.let { toResponse(c, UserSummary.from(it), userId, ownerId) } }
    }

    /**
     * 댓글을 쓴다.
     *
     * @param userId 나.
     * @param prayerId 기도제목.
     * @param request 내용·공개 범위.
     * @return 만들어진 댓글.
     */
    @Transactional
    fun create(userId: UUID, prayerId: UUID, request: CreateCommentRequest): CommentResponse {
        val prayer = viewableOr404(userId, prayerId)
        val ownerId = requireNotNull(prayer.owner.id)
        val me = users.findById(userId).orElseThrow { ResponseStatusException(HttpStatus.UNAUTHORIZED) }
        val saved = comments.save(Comment(prayerId, userId, request.body.trim(), request.visibility, clock.instant(), null))
        if (ownerId != userId) notificationService.commented(prayer, me)
        return toResponse(saved, UserSummary.from(me), userId, ownerId)
    }

    /**
     * 댓글을 지운다(소프트). 작성자 또는 기도제목 주인만. 이미 지워졌거나 없으면 조용히 204.
     *
     * @param userId 나.
     * @param commentId 댓글.
     * @throws ResponseStatusException 403(권한 없음).
     */
    @Transactional
    fun delete(userId: UUID, commentId: UUID) {
        val comment = comments.findById(commentId).orElse(null) ?: return
        if (comment.deletedAt != null) return
        val ownerId =
            prayers
                .findById(comment.prayerId)
                .orElse(null)
                ?.owner
                ?.id
        if (comment.authorId != userId && ownerId != userId) throw ResponseStatusException(HttpStatus.FORBIDDEN)
        comment.deletedAt = clock.instant()
    }

    /**
     * @param prayerIds 기도제목들.
     * @return 기도제목 ID → 살아 있는 댓글 수.
     */
    @Transactional(readOnly = true)
    fun countByPrayer(prayerIds: Collection<UUID>): Map<UUID, Int> {
        if (prayerIds.isEmpty()) return emptyMap()
        return comments.countByPrayer(prayerIds).associate { (it[0] as UUID) to (it[1] as Number).toInt() }
    }

    private fun viewableOr404(userId: UUID, prayerId: UUID): Prayer {
        val prayer = prayers.findById(prayerId).orElse(null)
        if (prayer == null || !accessPolicy.canView(userId, prayer)) throw ResponseStatusException(HttpStatus.NOT_FOUND)
        return prayer
    }

    private fun toResponse(c: Comment, author: UserSummary, userId: UUID, ownerId: UUID) =
        CommentResponse(
            id = requireNotNull(c.id),
            prayerId = c.prayerId,
            author = author,
            body = c.body,
            visibility = c.visibility,
            createdAt = c.createdAt,
            mine = c.authorId == userId,
            deletable = c.authorId == userId || ownerId == userId,
        )
}
