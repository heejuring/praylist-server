/*
 * 파일 목적: 기도제목 접근 규칙(기획서 06 "권한 검사")을 DB 없이 전부 고정하는 단위 테스트.
 * 규칙이 바뀌면 이 테스트부터 바뀌어야 한다.
 */
package com.praylist.server.prayer

import com.praylist.server.user.User
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalTime
import java.util.UUID

class PrayerAccessPolicyTest {
    private val ownerId = UUID.randomUUID()
    private val friendId = UUID.randomUUID()
    private val strangerId = UUID.randomUUID()
    private val blockedId: UUID = UUID.randomUUID()
    private val owner = user(ownerId)
    private val policy =
        PrayerAccessPolicy(
            friendshipChecker = { a, b -> setOf(a, b) == setOf(ownerId, friendId) },
            blockChecker = { a, b -> setOf(a, b) == setOf(ownerId, blockedId) },
        )

    @Test
    fun `주인은 공개 범위와 상관없이 보고 고칠 수 있다`() {
        for (visibility in PrayerVisibility.entries) {
            val prayer = prayer(visibility)
            assertTrue(policy.canView(ownerId, prayer))
            assertTrue(policy.canModify(ownerId, prayer))
        }
    }

    @Test
    fun `친구 공개는 친구만 볼 수 있고, 비공개는 친구도 못 본다, 전체 공개는 누구나 본다`() {
        assertTrue(policy.canView(friendId, prayer(PrayerVisibility.FRIENDS)))
        assertFalse(policy.canView(strangerId, prayer(PrayerVisibility.FRIENDS)))
        assertFalse(policy.canView(friendId, prayer(PrayerVisibility.PRIVATE)))
        assertTrue(policy.canView(strangerId, prayer(PrayerVisibility.PUBLIC)))
    }

    @Test
    fun `차단 관계면 전체 공개 기도제목도 보이지 않는다`() {
        assertFalse(policy.canView(blockedId, prayer(PrayerVisibility.PUBLIC)))
        assertTrue(policy.canView(strangerId, prayer(PrayerVisibility.PUBLIC)))
    }

    @Test
    fun `주인이 아니면 공개 범위와 상관없이 고칠 수 없다`() {
        assertFalse(policy.canModify(friendId, prayer(PrayerVisibility.PUBLIC)))
        assertFalse(policy.canModify(strangerId, prayer(PrayerVisibility.PUBLIC)))
    }

    @Test
    fun `소프트 삭제된 기도제목은 주인에게도 보이지 않는다`() {
        val deleted = prayer(PrayerVisibility.PUBLIC).apply { deletedAt = Instant.now() }
        assertFalse(policy.canView(ownerId, deleted))
        assertFalse(policy.canModify(ownerId, deleted))
    }

    @Test
    fun `친구 모듈이 아무도 친구가 아니라고 하면 친구 공개도 남에게는 보이지 않는다`() {
        val noFriends = PrayerAccessPolicy(friendshipChecker = { _, _ -> false }, blockChecker = { _, _ -> false })
        assertFalse(noFriends.canView(friendId, prayer(PrayerVisibility.FRIENDS)))
    }

    private fun prayer(visibility: PrayerVisibility) =
        Prayer(
            owner = owner,
            title = "t",
            content = null,
            category = PrayerCategory.PERSONAL,
            visibility = visibility,
            isPinned = false,
            status = PrayerStatus.PRAYING,
            answeredAt = null,
            answerNote = null,
            sourcePrayerId = null,
            createdAt = Instant.EPOCH,
            updatedAt = Instant.EPOCH,
            deletedAt = null,
        )

    private fun user(id: UUID) =
        User(
            googleSub = id.toString(),
            email = "$id@x.com",
            handle = "h",
            displayName = "n",
            avatarUrl = null,
            reminderEnabled = true,
            reminderTime = LocalTime.NOON,
            notifPrefs = "{}",
            createdAt = Instant.EPOCH,
            updatedAt = Instant.EPOCH,
            deletedAt = null,
        ).apply { this.id = id }
}
