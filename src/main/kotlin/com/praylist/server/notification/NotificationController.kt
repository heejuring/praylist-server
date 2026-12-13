/*
 * 파일 목적: 알림 목록·읽음 처리·푸시 토큰 REST API.
 */
package com.praylist.server.notification

import com.praylist.server.auth.userId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/**
 * 알림 컨트롤러.
 *
 * @param service 알림 규칙.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Notifications", description = "알림 목록, 읽음 처리, 푸시 토큰")
class NotificationController(
    private val service: NotificationService,
) {
    /**
     * @param jwt 나.
     * @return 최신 50개와 안 읽은 개수.
     */
    @Operation(summary = "알림 목록")
    @GetMapping("/notifications")
    fun list(
        @AuthenticationPrincipal jwt: Jwt,
    ): NotificationListResponse = service.list(jwt.userId())

    /** @param jwt 나. */
    @Operation(summary = "모두 읽음 처리", description = "알림 화면을 열었을 때 부른다.")
    @PostMapping("/notifications/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun readAll(
        @AuthenticationPrincipal jwt: Jwt,
    ) = service.markAllRead(jwt.userId())

    /**
     * @param jwt 나.
     * @param body 토큰.
     */
    @Operation(summary = "푸시 토큰 등록", description = "앱이 FCM 토큰을 받을 때마다 부른다(멱등).")
    @PutMapping("/push-tokens")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun register(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody body: PushTokenRequest,
    ) = service.registerToken(jwt.userId(), body.token.trim())

    /**
     * @param jwt 나.
     * @param token 토큰.
     */
    @Operation(summary = "푸시 토큰 삭제", description = "로그아웃할 때 부른다. 내 토큰이 아니면 무시.")
    @DeleteMapping("/push-tokens/{token}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun remove(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable token: String,
    ) = service.removeToken(jwt.userId(), token)
}
