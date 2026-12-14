/*
 * 파일 목적: 기도제목 API 의 요청·응답 모양(DTO). 앱의 Retrofit 모델(PrayerApi.kt)과 필드 이름이 같아야 한다.
 *
 * 이 파일이 존재하는 이유:
 *  - 엔티티를 그대로 JSON 으로 내보내면 지연 로딩 필드·내부 컬럼이 새고, 앱 계약이 DB 구조에 묶인다.
 *  - 검증 규칙(@Size 등)을 요청 DTO 에 두어 컨트롤러에 닿기 전에 400 으로 거른다. DB CHECK 는 마지막 방어선.
 */
package com.praylist.server.prayer

import com.praylist.server.media.MediaResponse
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * 기도제목 작성 요청.
 *
 * @property title 제목(필수, 1~100자).
 * @property content 내용(선택, 2000자 이하).
 * @property category 개인/중보. 소문자 값(personal·intercession).
 * @property visibility 공개 범위. 생략하면 비공개(기획서 11 "기본은 비공개").
 */
data class CreatePrayerRequest(
    @field:NotBlank
    @field:Size(max = 100)
    val title: String,
    @field:Size(max = 2000)
    val content: String? = null,
    val category: PrayerCategory,
    val visibility: PrayerVisibility = PrayerVisibility.PRIVATE,
)

/**
 * 기도제목 수정 요청. 보낸 필드만 바뀐다.
 *
 * @property title 새 제목.
 * @property content 새 내용. 빈 문자열을 보내면 내용을 지운다.
 * @property category 새 분류.
 * @property visibility 새 공개 범위.
 * @property isPinned 상단 고정 여부.
 */
data class UpdatePrayerRequest(
    @field:Size(min = 1, max = 100)
    val title: String? = null,
    @field:Size(max = 2000)
    val content: String? = null,
    val category: PrayerCategory? = null,
    val visibility: PrayerVisibility? = null,
    val isPinned: Boolean? = null,
)

/**
 * 응답 완료 요청.
 *
 * @property answerNote 응답 기록(선택, 2000자 이하).
 */
data class AnswerPrayerRequest(
    @field:Size(max = 2000)
    val answerNote: String? = null,
)

/**
 * 기도제목 응답. 목록·상세·작성·수정이 모두 이 모양을 돌려준다.
 *
 * @property id 기도제목 UUID.
 * @property title 제목.
 * @property content 내용.
 * @property category 개인/중보.
 * @property visibility 공개 범위.
 * @property isPinned 상단 고정.
 * @property status 기도 중 / 응답받음.
 * @property answeredAt 응답 처리 시각.
 * @property answerNote 응답 기록.
 * @property sourcePrayerId 함께 기도하기 원본 id. 원본이면 생략.
 * @property createdAt 작성 시각(D+n 기준).
 * @property updatedAt 수정 시각.
 * @property checkedToday 기준 날짜에 체크했는지.
 * @property weekCheckCount 이번 주(월~기준일) 체크 횟수.
 * @property totalCheckCount 전체 체크 횟수.
 * @property media 업로드가 끝난 사진·영상 목록(표시 순서). 없으면 빈 배열.
 * @property source "함께 기도하기"로 가져온 사본이면 원본 정보. 원본이 지워졌거나 볼 수 없으면 null.
 * @property coPrayerCount 이 기도제목을 함께 기도하는 사람 수(살아 있는 사본 개수). 내 원본에만 의미 있다.
 */
data class PrayerResponse(
    val id: UUID,
    val title: String,
    val content: String?,
    val category: PrayerCategory,
    val visibility: PrayerVisibility,
    val isPinned: Boolean,
    val status: PrayerStatus,
    val answeredAt: Instant?,
    val answerNote: String?,
    val sourcePrayerId: UUID?,
    val createdAt: Instant,
    val updatedAt: Instant,
    val checkedToday: Boolean,
    val weekCheckCount: Int,
    val totalCheckCount: Int,
    val media: List<MediaResponse> = emptyList(),
    val source: SourceInfo? = null,
    val coPrayerCount: Int = 0,
) {
    /** 엔티티 → 응답 변환. */
    companion object {
        /**
         * @param prayer 엔티티.
         * @param stats 체크 집계.
         * @param media 업로드가 끝난 사진·영상(표시 순서).
         * @param source 이 기도제목이 "함께 기도하기" 사본이면 원본 정보.
         * @param coPrayerCount 이 기도제목을 함께 기도하는 사람 수(사본 개수).
         * @return 응답 DTO.
         */
        fun from(
            prayer: Prayer,
            stats: CheckStats,
            media: List<MediaResponse> = emptyList(),
            source: SourceInfo? = null,
            coPrayerCount: Int = 0,
        ) = PrayerResponse(
            id = requireNotNull(prayer.id),
            title = prayer.title,
            content = prayer.content,
            category = prayer.category,
            visibility = prayer.visibility,
            isPinned = prayer.isPinned,
            status = prayer.status,
            answeredAt = prayer.answeredAt,
            answerNote = prayer.answerNote,
            sourcePrayerId = prayer.sourcePrayerId,
            createdAt = prayer.createdAt,
            updatedAt = prayer.updatedAt,
            checkedToday = stats.checkedToday,
            weekCheckCount = stats.weekCount,
            totalCheckCount = stats.totalCount,
            media = media,
            source = source,
            coPrayerCount = coPrayerCount,
        )
    }
}

/**
 * "함께 기도하기" 사본이 가리키는 원본 정보.
 *
 * @property prayerId 원본 기도제목.
 * @property ownerId 원본 주인의 사용자 ID(프로필로 갈 때 쓴다).
 * @property ownerHandle 원본 주인의 @아이디.
 * @property ownerDisplayName 원본 주인의 닉네임.
 * @property status 원본 상태(응답받았으면 사본 화면에 ✨ 표시).
 */
data class SourceInfo(
    val prayerId: UUID,
    val ownerId: UUID,
    val ownerHandle: String,
    val ownerDisplayName: String,
    val status: PrayerStatus,
)
