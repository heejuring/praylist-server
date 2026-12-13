/*
 * 파일 목적: 우리 서버의 토큰(access JWT + refresh 토큰)을 발급하고, refresh 토큰으로 새 토큰을 바꿔 준다.
 *
 * 이 파일이 존재하는 이유:
 *  - 소셜 ID 토큰은 로그인 순간에 한 번만 쓰고, 이후 API 호출은 우리 토큰으로 한다.
 *    카카오·구글 토큰 수명에 우리 서비스가 끌려가지 않고, 매 요청마다 외부 서버를 부르지 않아도 된다.
 *  - 기획서 07 "인증": access 30분(JWT, 서버 저장 없음), refresh 30일(서버에 해시 저장, 재발급할 때마다 교체).
 */
package com.praylist.server.auth

import com.praylist.server.user.User
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.util.Base64
import java.util.UUID

/**
 * 앱에 돌려줄 토큰 한 쌍.
 *
 * @property accessToken API 호출 때 `Authorization: Bearer`로 보내는 JWT.
 * @property accessTokenExpiresInSeconds access 토큰이 몇 초 뒤 만료되는지. 앱이 미리 재발급할 시점을 정하는 데 쓴다.
 * @property refreshToken access 토큰이 만료되면 새 쌍을 받을 때 쓰는 불투명 문자열. 한 번 쓰면 폐기된다.
 * @property userId 토큰 주인의 UUID.
 * @property handle 토큰 주인의 @아이디.
 * @property displayName 토큰 주인의 닉네임.
 *  엔티티 대신 값만 담는다. 트랜잭션이 끝난 뒤(컨트롤러)에 엔티티의 지연 로딩 필드를 읽으면 실패하기 때문이다.
 */
data class IssuedTokens(
    val accessToken: String,
    val accessTokenExpiresInSeconds: Long,
    val refreshToken: String,
    val userId: UUID,
    val handle: String,
    val displayName: String,
)

/** refresh 토큰이 없거나, 만료됐거나, 이미 사용·폐기돼 재발급할 수 없을 때 던진다. 컨트롤러에서 401로 바뀐다. */
class InvalidRefreshTokenException : RuntimeException("refresh 토큰이 유효하지 않음")

/**
 * 토큰 발급·교체 서비스.
 *
 * @param jwtEncoder 우리 서명 키로 JWT를 만드는 인코더([AuthConfig]).
 * @param refreshTokenRepository refresh 토큰 해시 저장소.
 * @param properties 토큰 수명 설정.
 * @param clock 현재 시각. 테스트에서 시간을 고정할 수 있도록 주입받는다.
 */
@Service
class TokenService(
    private val jwtEncoder: JwtEncoder,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val properties: AuthProperties,
    private val clock: Clock,
) {
    private val secureRandom = SecureRandom()

    /**
     * 사용자에게 새 토큰 한 쌍을 발급한다. 로그인할 때 부른다.
     *
     * @param user 이미 저장되어 id가 있는 사용자.
     * @return access + refresh 토큰.
     */
    @Transactional
    fun issue(user: User): IssuedTokens {
        val now = clock.instant()
        val userId = requireNotNull(user.id) { "저장되지 않은 사용자에게는 토큰을 발급할 수 없음" }
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(ISSUER)
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(now.plus(properties.accessTokenTtl))
                .build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        val accessToken = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue

        val rawRefreshToken = newRandomToken()
        refreshTokenRepository.save(
            RefreshToken(
                user = user,
                tokenHash = sha256Hex(rawRefreshToken),
                expiresAt = now.plus(properties.refreshTokenTtl),
                revokedAt = null,
                createdAt = now,
            ),
        )
        return IssuedTokens(
            accessToken = accessToken,
            accessTokenExpiresInSeconds = properties.accessTokenTtl.seconds,
            refreshToken = rawRefreshToken,
            userId = userId,
            handle = user.handle,
            displayName = user.displayName,
        )
    }

    /**
     * refresh 토큰을 폐기하고 새 토큰 한 쌍으로 바꿔 준다(회전 방식).
     *
     * 매번 교체하므로 refresh 토큰이 유출돼도 정상 사용자가 한 번 재발급하면 유출된 토큰은 쓸 수 없게 된다.
     *
     * @param rawRefreshToken 앱이 보관하던 refresh 토큰 원문.
     * @return 새 access + refresh 토큰.
     * @throws InvalidRefreshTokenException 발급한 적 없거나, 만료됐거나, 이미 사용된 토큰일 때.
     */
    @Transactional
    fun refresh(rawRefreshToken: String): IssuedTokens {
        val now = clock.instant()
        val stored = refreshTokenRepository.findByTokenHash(sha256Hex(rawRefreshToken))
        // 조건 순서가 중요하다: 만료 확인을 먼저 해서, 만료된 토큰은 폐기 UPDATE까지 가지 않게 한다.
        val usable = stored != null && stored.expiresAt > now && refreshTokenRepository.revokeIfActive(requireNotNull(stored.id), now) == 1
        if (!usable) throw InvalidRefreshTokenException()
        return issue(requireNotNull(stored).user)
    }

    /** 32바이트(256비트) 난수를 URL에 안전한 Base64로. 추측이 불가능해야 하므로 SecureRandom을 쓴다. */
    private fun newRandomToken(): String {
        val bytes = ByteArray(REFRESH_TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** 토큰 생성·해시 상수. */
    companion object {
        /** access 토큰의 `iss`. 다른 서비스가 같은 키로 만든 토큰과 섞이지 않게 검증 때 확인한다. */
        const val ISSUER = "praylist"

        private const val REFRESH_TOKEN_BYTES = 32

        /**
         * 문자열의 SHA-256 해시를 소문자 16진수 64자로 만든다. refresh_tokens.token_hash 형식과 같다.
         *
         * @param value 해시할 원문.
         * @return 64자 16진수.
         */
        fun sha256Hex(value: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(value.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
}
