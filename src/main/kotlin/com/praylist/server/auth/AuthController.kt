/*
 * 파일 목적: 로그인·토큰 재발급 HTTP API. (기획서 06 "API": POST /auth/{provider}, POST /auth/refresh)
 *
 * 이 파일이 존재하는 이유:
 *  - 앱이 인증 없이 부를 수 있는 유일한 쓰기 API다. 그래서 SecurityConfig의 공개 경로에도 등록되어 있다.
 *  - 요청·응답 모양(DTO)을 이 파일에 함께 두어, 앱 개발자가 한 파일만 보고 계약을 이해할 수 있게 한다.
 */
package com.praylist.server.auth

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

/**
 * 소셜 로그인 요청 본문.
 *
 * @property idToken 구글 Credential Manager가 앱에 준 ID 토큰(JWT).
 */
data class LoginRequest(
    @field:NotBlank
    val idToken: String,
)

/**
 * 토큰 재발급 요청 본문.
 *
 * @property refreshToken 앱이 보관하던 refresh 토큰.
 */
data class RefreshRequest(
    @field:NotBlank
    val refreshToken: String,
)

/**
 * 로그인한 사용자 요약.
 *
 * @property id 사용자 UUID.
 * @property handle @아이디. 첫 로그인 때 서버가 이메일에서 만들어 준다.
 * @property displayName 닉네임.
 */
data class UserResponse(
    val id: UUID,
    val handle: String,
    val displayName: String,
)

/**
 * 로그인·재발급 응답 본문.
 *
 * @property accessToken API 호출용 JWT. 30분 유효.
 * @property accessTokenExpiresIn access 토큰 남은 수명(초).
 * @property refreshToken 다음 재발급에 쓸 토큰. 이전 refresh 토큰은 이 응답과 함께 무효가 된다.
 * @property user 토큰 주인.
 */
data class TokenResponse(
    val accessToken: String,
    val accessTokenExpiresIn: Long,
    val refreshToken: String,
    val user: UserResponse,
)

/**
 * `/api/v1/auth` 엔드포인트.
 *
 * @param authService 로그인 흐름.
 * @param tokenService 재발급 흐름.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Auth", description = "소셜 로그인과 토큰 재발급")
@SecurityRequirements // 로그인 전에 부르는 API라 Bearer 토큰이 필요 없다(Swagger 표시용).
class AuthController(
    private val authService: AuthService,
    private val tokenService: TokenService,
) {
    /**
     * 소셜 ID 토큰으로 로그인(처음이면 가입)한다.
     *
     * @param provider `google` (v1은 구글만 지원).
     * @param request ID 토큰.
     * @return 우리 토큰 한 쌍.
     */
    @Operation(summary = "소셜 로그인", description = "구글 ID 토큰을 검증하고 프레이리스트 토큰을 발급한다. 처음이면 가입된다.")
    @ApiResponse(responseCode = "200", description = "로그인 성공")
    @ApiResponse(responseCode = "401", description = "ID 토큰이 위조·만료됐거나 다른 앱용")
    @ApiResponse(responseCode = "404", description = "지원하지 않는 provider")
    @PostMapping("/{provider}")
    fun login(
        @PathVariable provider: String,
        @Valid @RequestBody request: LoginRequest,
    ): TokenResponse {
        val socialProvider = SocialProvider.fromPath(provider) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        return authService.login(socialProvider, request.idToken).toResponse()
    }

    /**
     * refresh 토큰으로 새 토큰 한 쌍을 받는다.
     *
     * @param request refresh 토큰.
     * @return 새 토큰 한 쌍.
     */
    @Operation(summary = "토큰 재발급", description = "refresh 토큰을 폐기하고 새 access·refresh 토큰을 발급한다.")
    @ApiResponse(responseCode = "200", description = "재발급 성공")
    @ApiResponse(responseCode = "401", description = "refresh 토큰이 만료·폐기됐거나 이미 사용됨. 앱은 다시 로그인해야 한다")
    @PostMapping("/refresh")
    fun refresh(
        @Valid @RequestBody request: RefreshRequest,
    ): TokenResponse = tokenService.refresh(request.refreshToken).toResponse()

    private fun IssuedTokens.toResponse() =
        TokenResponse(
            accessToken = accessToken,
            accessTokenExpiresIn = accessTokenExpiresInSeconds,
            refreshToken = refreshToken,
            user = UserResponse(id = userId, handle = handle, displayName = displayName),
        )
}
