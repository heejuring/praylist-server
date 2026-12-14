/*
 * 파일 목적: 친구 REST API — 아이디 검색, 신청·수락·거절, 친구 목록·끊기, 친구 피드.
 */
package com.praylist.server.friend

import com.praylist.server.auth.userId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

/**
 * 친구 컨트롤러.
 *
 * @param service 친구 규칙.
 * @param feed 피드.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Friends", description = "친구 신청·수락, 친구 피드")
class FriendController(
    private val service: FriendshipService,
    private val feed: FeedService,
) {
    /**
     * @param jwt 나.
     * @param handle 찾을 @아이디.
     * @return 사람과 관계.
     */
    @Operation(summary = "아이디로 사람 찾기", description = "정확히 일치하는 @아이디 한 명. 대소문자 무관. 관계(없음/신청됨/받음/친구)를 함께 준다.")
    @ApiResponse(responseCode = "200", description = "결과")
    @ApiResponse(responseCode = "404", description = "그런 아이디 없음")
    @GetMapping("/users/search")
    fun search(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam handle: String,
    ): UserSearchResponse = service.search(jwt.userId(), handle)

    /**
     * @param jwt 나.
     * @param body 상대 아이디.
     * @return 신청 행(201). 상대가 먼저 신청해 뒀으면 바로 친구가 된다.
     */
    @Operation(summary = "친구 신청")
    @ApiResponse(responseCode = "201", description = "신청됨(또는 즉시 친구)")
    @ApiResponse(responseCode = "409", description = "이미 신청했거나 친구")
    @PostMapping("/friends/requests")
    @ResponseStatus(HttpStatus.CREATED)
    fun request(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody body: FriendRequestBody,
    ): FriendRequestResponse = service.request(jwt.userId(), body.handle)

    /**
     * @param jwt 나.
     * @return 받은·보낸 신청.
     */
    @Operation(summary = "대기 중인 신청 목록", description = "incoming=true 는 내가 받은 신청(수락 가능), false 는 내가 보낸 신청(취소 가능).")
    @GetMapping("/friends/requests")
    fun pending(
        @AuthenticationPrincipal jwt: Jwt,
    ): List<FriendRequestResponse> = service.pendingRequests(jwt.userId())

    /**
     * @param jwt 나.
     * @param id 신청 행.
     * @return 친구가 된 상대.
     */
    @Operation(summary = "신청 수락")
    @ApiResponse(responseCode = "200", description = "친구가 됨")
    @ApiResponse(responseCode = "404", description = "내가 받은 대기 중 신청이 아님")
    @PostMapping("/friends/requests/{id}/accept")
    fun accept(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
    ): FriendResponse = service.accept(jwt.userId(), id)

    /**
     * @param jwt 나.
     * @param id 신청 행.
     */
    @Operation(summary = "신청 거절 또는 취소", description = "받은 신청이면 거절, 보낸 신청이면 취소. 없어도 204.")
    @DeleteMapping("/friends/requests/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun decline(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
    ) = service.decline(jwt.userId(), id)

    /**
     * @param jwt 나.
     * @return 친구 목록.
     */
    @Operation(summary = "친구 목록")
    @GetMapping("/friends")
    fun friends(
        @AuthenticationPrincipal jwt: Jwt,
    ): List<FriendResponse> = service.friends(jwt.userId())

    /**
     * @param jwt 나.
     * @param userId 끊을 친구.
     */
    @Operation(summary = "친구 끊기", description = "둘 사이의 함께 기도하기 연결도 끊긴다(사본은 남는다). 없어도 204.")
    @DeleteMapping("/friends/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unfriend(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable userId: UUID,
    ) = service.unfriend(jwt.userId(), userId)

    /**
     * @param jwt 나.
     * @param date 기기 로컬 날짜(집계 기준).
     * @return 친구들의 공개 기도제목, 최신순.
     */
    @Operation(summary = "친구 피드", description = "친구들의 기도 중인 '친구 공개' 기도제목. 내가 이미 함께 기도 중인지(coPraying) 표시.")
    @GetMapping("/feed")
    fun feed(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
    ): List<FeedItemResponse> = feed.feed(jwt.userId(), date)

    /**
     * 친구 한 명의 공개 기도제목(프로필 화면).
     *
     * @param jwt 나.
     * @param userId 친구.
     * @return 그 친구의 기도 중인 '친구 공개' 기도제목, 최신순. 친구가 아니면 404.
     */
    @Operation(summary = "친구의 기도제목", description = "친구 한 명의 기도 중인 '친구 공개' 기도제목. 친구가 아니면 404.")
    @ApiResponse(responseCode = "200", description = "목록")
    @ApiResponse(responseCode = "404", description = "친구가 아니거나 없는 사람")
    @GetMapping("/users/{userId}/prayers")
    fun friendPrayers(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable userId: UUID,
    ): List<FeedItemResponse> = feed.friendPrayers(jwt.userId(), userId)
}
