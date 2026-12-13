/*
 * 파일 목적: 로그인한 사용자 자신에 대한 API — 프로필 조회·수정, 회원 탈퇴. (기획서 02 "프로필·설정", 화면 S11)
 *
 * 이 파일이 존재하는 이유:
 *  - 마이 화면이 @아이디·닉네임·리마인더 설정을 읽고 고친다.
 *  - 플레이 정책상 앱 안에서 계정과 데이터를 지울 수 있어야 한다(기획서 10). 탈퇴는 deleted_at 만 채우고
 *    refresh 토큰을 모두 폐기한다. 30일 안에 다시 로그인하면 되살아나고, 지나면 스케줄러가 완전히 지운다(Sprint 5).
 */
package com.praylist.server.user

import com.praylist.server.auth.RefreshTokenRepository
import com.praylist.server.auth.userId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.util.UUID

/**
 * 내 프로필 응답.
 *
 * @property id 사용자 UUID.
 * @property handle @아이디.
 * @property displayName 닉네임.
 * @property avatarUrl 프로필 사진 주소. 없으면 생략.
 * @property email 구글 이메일.
 * @property reminderEnabled 데일리 리마인더 on/off.
 * @property reminderTime 리마인더 시각("21:00").
 * @property notifPrefs 알림 종류별 on/off. 키: prayed · answered · comment · friend. 없는 키는 켠 것.
 * @property createdAt 가입 시각.
 */
data class ProfileResponse(
    val id: UUID,
    val handle: String,
    val displayName: String,
    val avatarUrl: String?,
    val email: String,
    val reminderEnabled: Boolean,
    val reminderTime: LocalTime,
    val notifPrefs: Map<String, Boolean>,
    val createdAt: Instant,
)

/**
 * 프로필 수정 요청. 모든 필드가 선택이며, 보낸 필드만 바뀐다.
 *
 * @property handle 새 @아이디. 소문자 영숫자·밑줄 3~30자.
 * @property displayName 새 닉네임. 1~50자.
 * @property reminderEnabled 리마인더 on/off.
 * @property reminderTime 리마인더 시각.
 * @property notifPrefs 바꿀 알림 설정. 보낸 키만 덮어쓴다(예: {"comment": false}).
 */
data class UpdateProfileRequest(
    @field:Pattern(regexp = "^[a-z0-9_]{3,30}$", message = "아이디는 소문자 영문·숫자·밑줄 3~30자")
    val handle: String? = null,
    @field:Size(min = 1, max = 50)
    val displayName: String? = null,
    val reminderEnabled: Boolean? = null,
    val reminderTime: LocalTime? = null,
    val notifPrefs: Map<String, Boolean>? = null,
)

/**
 * `/api/v1/me` 엔드포인트.
 *
 * @param userRepository 사용자 저장소.
 * @param refreshTokenRepository 탈퇴 때 토큰을 모두 폐기한다.
 * @param clock 수정·탈퇴 시각.
 * @param jsonMapper notif_prefs JSON ↔ Map.
 */
@RestController
@RequestMapping("/api/v1/me")
@Tag(name = "Me", description = "내 프로필과 계정")
class MeController(
    private val userRepository: UserRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val clock: Clock,
    private val jsonMapper: JsonMapper,
) {
    /**
     * 내 프로필을 돌려준다.
     *
     * @param jwt 인증된 access 토큰.
     * @return 프로필.
     */
    @Operation(summary = "내 프로필 조회")
    @ApiResponse(responseCode = "200", description = "프로필")
    @GetMapping
    @Transactional(readOnly = true)
    fun me(
        @AuthenticationPrincipal jwt: Jwt,
    ): ProfileResponse = currentUser(jwt).toResponse()

    /**
     * 프로필을 수정한다. @아이디가 다른 사람과 겹치면 409.
     *
     * @param jwt 인증된 access 토큰.
     * @param request 바꿀 값들.
     * @return 수정된 프로필.
     */
    @Operation(summary = "내 프로필 수정", description = "보낸 필드만 바뀐다. 아이디가 이미 쓰이고 있으면 409.")
    @ApiResponse(responseCode = "200", description = "수정됨")
    @ApiResponse(responseCode = "409", description = "아이디 중복")
    @PatchMapping
    @Transactional
    fun update(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: UpdateProfileRequest,
    ): ProfileResponse {
        val user = currentUser(jwt)
        request.handle?.let { handle ->
            if (!handle.equals(user.handle, ignoreCase = true) && userRepository.existsByHandleIgnoreCase(handle)) {
                throw ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 아이디입니다.")
            }
            user.handle = handle
        }
        request.displayName?.let { user.displayName = it.trim() }
        request.reminderEnabled?.let { user.reminderEnabled = it }
        request.reminderTime?.let { user.reminderTime = it }
        request.notifPrefs?.let { changes -> user.notifPrefs = jsonMapper.writeValueAsString(prefsOf(user) + changes) }
        user.updatedAt = clock.instant()
        return userRepository.save(user).toResponse()
    }

    /**
     * 회원 탈퇴. deleted_at 을 채우고 refresh 토큰을 모두 폐기한다. 이미 탈퇴 중이어도 204(다시 눌러도 안전).
     *
     * @param jwt 인증된 access 토큰.
     */
    @Operation(summary = "회원 탈퇴", description = "30일 유예 후 완전 삭제된다. 그 안에 다시 로그인하면 취소된다.")
    @ApiResponse(responseCode = "204", description = "탈퇴 접수")
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    fun delete(
        @AuthenticationPrincipal jwt: Jwt,
    ) {
        val now = clock.instant()
        val user = currentUser(jwt)
        if (user.deletedAt == null) user.deletedAt = now
        user.updatedAt = now
        userRepository.save(user)
        refreshTokenRepository.revokeAllByUser(user, now)
    }

    private fun currentUser(jwt: Jwt): User =
        userRepository.findById(jwt.userId()).orElseThrow { ResponseStatusException(HttpStatus.UNAUTHORIZED) }

    private fun User.toResponse() =
        ProfileResponse(
            id = requireNotNull(id),
            handle = handle,
            displayName = displayName,
            avatarUrl = avatarUrl,
            email = email,
            reminderEnabled = reminderEnabled,
            reminderTime = reminderTime,
            notifPrefs = prefsOf(this),
            createdAt = createdAt,
        )

    /** notif_prefs JSON → Map. 깨져 있으면 빈 Map(= 모두 켬). */
    private fun prefsOf(user: User): Map<String, Boolean> =
        runCatching {
            jsonMapper.readTree(user.notifPrefs).properties().associate { (key, value) -> key to value.asBoolean() }
        }.getOrDefault(emptyMap())
}
