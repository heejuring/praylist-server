/*
 * 파일 목적: 알림 규칙. 어떤 사건이 누구에게 어떤 문구로 가는지, 사용자가 꺼 둔 종류는 보내지 않는 것, 푸시 발송까지.
 *
 * 알림 3종(기획서 05) + 친구 2종:
 *  - prayed: 내 원본을 함께 기도하는 사람이 사본에 체크 → 원본 주인에게. 같은 사람·같은 기도제목은 하루 1번.
 *  - co_pray: 친구가 내 원본을 "함께 기도하기"로 가져감 → 원본 주인에게. 같은 사람·같은 기도제목은 하루 1번(취소·재참여 반복 방지).
 *  - answered: 원본이 응답받음 → 사본 주인 모두에게.
 *  - comment: 내 기도제목에 댓글 → 주인에게(작성자 본인 제외).
 *  - friend_request / friend_accepted.
 */
package com.praylist.server.notification

import com.praylist.server.friend.UserSummary
import com.praylist.server.prayer.Prayer
import com.praylist.server.prayer.PrayerRepository
import com.praylist.server.user.User
import com.praylist.server.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.ZoneId
import java.util.UUID

/**
 * 알림 서비스.
 *
 * @param notifications 알림 저장소.
 * @param pushTokens 폰 토큰.
 * @param users 받는 사람·행위자.
 * @param prayers 원본의 사본들.
 * @param pushSender 푸시 발송.
 * @param jsonMapper notif_prefs 파싱.
 * @param clock 시각.
 */
@Service
class NotificationService(
    private val notifications: NotificationRepository,
    private val pushTokens: PushTokenRepository,
    private val users: UserRepository,
    private val prayers: PrayerRepository,
    private val pushSender: PushSender,
    private val jsonMapper: JsonMapper,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 사본에 체크 → 원본 주인에게 "○○님이 기도했어요". 하루에 같은 사람·같은 원본은 한 번만.
     *
     * @param copy 체크된 사본(sourcePrayerId 가 있어야 한다).
     * @param actorId 체크한 사람(사본 주인).
     */
    @Transactional
    fun prayed(copy: Prayer, actorId: UUID) {
        val sourceId = copy.sourcePrayerId ?: return
        val source = prayers.findById(sourceId).orElse(null)?.takeIf { it.isAlive }
        val actor = users.findById(actorId).orElse(null)
        if (source == null || actor == null) return
        val ownerId = requireNotNull(source.owner.id)
        if (sentToday(ownerId, NotificationKind.PRAYED, actorId, sourceId)) return
        notify(ownerId, NotificationKind.PRAYED, actor, sourceId, "${actor.displayName}님이 「${source.title}」을 함께 기도했어요 🙏")
    }

    /** 오늘(한국 시간) 같은 받는 사람·종류·행위자·기도제목으로 이미 알림을 만들었는지. */
    private fun sentToday(userId: UUID, kind: NotificationKind, actorId: UUID, prayerId: UUID): Boolean {
        val todayStart =
            clock
                .instant()
                .atZone(KOREA)
                .toLocalDate()
                .atStartOfDay(KOREA)
                .toInstant()
        return notifications.existsByUserIdAndKindAndActorIdAndPrayerIdAndCreatedAtAfter(userId, kind, actorId, prayerId, todayStart)
    }

    /**
     * 함께 기도하기 → 원본 주인에게 "○○님이 「제목」을 함께 기도하기 시작했어요". 취소했다 다시 눌러도 하루에 한 번만.
     *
     * @param copy 방금 만들어진 사본(sourcePrayerId 가 있어야 한다).
     * @param actorId 가져간 사람(사본 주인).
     */
    @Transactional
    fun coPrayed(copy: Prayer, actorId: UUID) {
        val sourceId = copy.sourcePrayerId ?: return
        val source = prayers.findById(sourceId).orElse(null)?.takeIf { it.isAlive }
        val actor = users.findById(actorId).orElse(null)
        if (source == null || actor == null) return
        val ownerId = requireNotNull(source.owner.id)
        if (sentToday(ownerId, NotificationKind.CO_PRAY, actorId, sourceId)) return
        notify(ownerId, NotificationKind.CO_PRAY, actor, sourceId, "${actor.displayName}님이 「${source.title}」을 함께 기도하기 시작했어요 🤝")
    }

    /**
     * 원본이 응답받음 → 살아 있는 사본 주인 모두에게.
     *
     * @param source 응답받은 기도제목.
     */
    @Transactional
    fun answered(source: Prayer) {
        val sourceId = requireNotNull(source.id)
        val owner = source.owner
        prayers.findAllBySourcePrayerIdAndDeletedAtIsNull(sourceId).forEach { copy ->
            notify(
                requireNotNull(copy.owner.id),
                NotificationKind.ANSWERED,
                owner,
                sourceId,
                "${owner.displayName}님의 「${source.title}」 기도가 응답받았어요 ✨",
            )
        }
    }

    /**
     * 댓글 → 기도제목 주인에게.
     *
     * @param prayer 기도제목.
     * @param author 댓글 작성자(주인 본인이 아님).
     */
    @Transactional
    fun commented(prayer: Prayer, author: User) {
        notify(
            requireNotNull(prayer.owner.id),
            NotificationKind.COMMENT,
            author,
            requireNotNull(prayer.id),
            "${author.displayName}님이 「${prayer.title}」에 댓글을 남겼어요 💬",
        )
    }

    /**
     * @param toUserId 신청받은 사람.
     * @param from 신청한 사람.
     */
    @Transactional
    fun friendRequested(toUserId: UUID, from: User) {
        notify(toUserId, NotificationKind.FRIEND_REQUEST, from, null, "${from.displayName}님이 친구 신청을 보냈어요")
    }

    /**
     * @param toUserId 신청했던 사람.
     * @param from 수락한 사람.
     */
    @Transactional
    fun friendAccepted(toUserId: UUID, from: User) {
        notify(toUserId, NotificationKind.FRIEND_ACCEPTED, from, null, "${from.displayName}님이 친구 신청을 수락했어요 🎉")
    }

    /**
     * @param userId 나.
     * @return 최신 50개 + 안 읽은 개수.
     */
    @Transactional(readOnly = true)
    fun list(userId: UUID): NotificationListResponse {
        val rows = notifications.findTop50ByUserIdOrderByCreatedAtDesc(userId)
        val actors = users.findAllById(rows.mapNotNull { it.actorId }.distinct()).associateBy { requireNotNull(it.id) }
        val items =
            rows.map { n ->
                NotificationResponse(
                    id = requireNotNull(n.id),
                    kind = n.kind,
                    actor = n.actorId?.let { actors[it] }?.let { UserSummary.from(it) },
                    prayerId = n.prayerId,
                    body = n.body,
                    read = n.readAt != null,
                    createdAt = n.createdAt,
                )
            }
        return NotificationListResponse(items, notifications.countByUserIdAndReadAtIsNull(userId))
    }

    /** @param userId 나. 모두 읽음 처리. */
    @Transactional
    fun markAllRead(userId: UUID) {
        notifications.markAllRead(userId, clock.instant())
    }

    /**
     * 폰 토큰 등록. 이미 있으면 주인·시각만 갱신(다른 계정으로 로그인한 경우).
     *
     * @param userId 나.
     * @param token FCM 토큰.
     */
    @Transactional
    fun registerToken(userId: UUID, token: String) {
        val now = clock.instant()
        val row = pushTokens.findById(token).orElse(null)
        if (row == null) {
            pushTokens.save(PushToken(token, userId, "android", now))
        } else {
            row.userId = userId
            row.updatedAt = now
        }
    }

    /**
     * 폰 토큰 삭제(로그아웃). 내 것일 때만.
     *
     * @param userId 나.
     * @param token FCM 토큰.
     */
    @Transactional
    fun removeToken(userId: UUID, token: String) {
        pushTokens
            .findById(token)
            .orElse(null)
            ?.takeIf { it.userId == userId }
            ?.let { pushTokens.delete(it) }
    }

    /** 공통: 설정 확인 → 행 저장 → 푸시. 받는 사람이 그 종류를 꺼 뒀으면 아무 일도 하지 않는다. */
    private fun notify(userId: UUID, kind: NotificationKind, actor: User, prayerId: UUID?, body: String) {
        val recipient = users.findById(userId).orElse(null)?.takeIf { it.deletedAt == null } ?: return
        if (!enabled(recipient, kind)) return
        notifications.save(Notification(userId, kind, actor.id, prayerId, body, null, clock.instant()))
        val tokens = pushTokens.findAllByUserId(userId)
        if (tokens.isEmpty()) return
        val data =
            buildMap {
                put("kind", kind.dbValue)
                prayerId?.let { put("prayerId", it.toString()) }
            }
        runCatching { pushSender.send(tokens.map { it.token }, PushMessage(PUSH_TITLE, body, data)) }
            .onSuccess { dead -> if (dead.isNotEmpty()) pushTokens.deleteAllById(dead) }
            .onFailure { log.warn("푸시 발송 실패(알림 행은 저장됨): {}", it.toString()) }
    }

    /** notif_prefs JSON 에서 종류별 on/off. 키가 없거나 JSON 이 깨져 있으면 켠 것으로 본다. */
    private fun enabled(user: User, kind: NotificationKind): Boolean =
        runCatching { jsonMapper.readTree(user.notifPrefs).get(kind.prefKey)?.asBoolean() ?: true }.getOrDefault(true)

    private companion object {
        const val PUSH_TITLE = "프레이리스트"
        val KOREA: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
