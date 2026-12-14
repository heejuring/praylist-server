/*
 * 파일 목적: 인증에 필요한 빈(시계, 우리 JWT 인코더·디코더, 구글 ID 토큰 검증기)을 만든다.
 *
 * 이 파일이 존재하는 이유:
 *  - 같은 서명 키로 발급(인코더)과 검증(디코더)을 해야 하므로 두 빈을 한곳에서 만든다.
 *  - 소셜 디코더는 Spring 빈으로 따로 등록하지 않는다. JwtDecoder 빈이 여러 개면 Spring Security가
 *    어느 것으로 우리 access 토큰을 검증할지 모호해지기 때문이다. 검증기 안에만 넣어 둔다.
 *  - access 토큰은 서버에 저장하지 않으므로 탈퇴(deleted_at)만으로는 무효가 되지 않는다. 그래서 디코더가
 *    서명·만료 확인 뒤 "토큰 주인이 아직 살아 있는 계정인지"를 DB 로 한 번 더 확인한다(기획서 11 "데이터·탈퇴").
 */
package com.praylist.server.auth

import com.nimbusds.jose.jwk.source.ImmutableSecret
import com.praylist.server.user.UserRepository
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.time.Clock
import java.util.UUID
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * 인증 빈 설정.
 *
 * @param properties `praylist.auth` 설정.
 */
@Configuration
@EnableConfigurationProperties(AuthProperties::class)
class AuthConfig(
    private val properties: AuthProperties,
) {
    /** @return UTC 시스템 시계. 서비스들은 `Instant.now()` 대신 이 빈을 써서 테스트에서 시간을 바꿀 수 있게 한다. */
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    /** @return 우리 access 토큰을 HS256으로 서명하는 인코더. */
    @Bean
    fun jwtEncoder(): JwtEncoder = NimbusJwtEncoder(ImmutableSecret(secretKey()))

    /**
     * Spring Security 리소스 서버가 `Authorization: Bearer` 토큰을 검증할 때 쓰는 디코더.
     *
     * @param userRepository 토큰 주인이 아직 살아 있는 계정인지 확인하는 데 쓴다.
     * @return 서명(HS256) + 만료 + 발급자(`praylist`) + 살아 있는 사용자(탈퇴·완전 삭제 아님)를 확인하는 디코더.
     */
    @Bean
    fun jwtDecoder(userRepository: UserRepository): JwtDecoder =
        NimbusJwtDecoder.withSecretKey(secretKey()).macAlgorithm(MacAlgorithm.HS256).build().apply {
            setJwtValidator(
                DelegatingOAuth2TokenValidator(
                    JwtValidators.createDefaultWithIssuer(TokenService.ISSUER),
                    activeUserValidator(userRepository),
                ),
            )
        }

    /**
     * 구글 ID 토큰 검증기.
     *
     * 공개키(JWKS)는 첫 검증 때 내려받아 캐시한다. 그래서 서버 기동은 외부 네트워크 없이도 성공한다.
     *
     * @return 회사별 공개키 주소와 aud(우리 앱 식별자) 규칙이 들어간 검증기.
     */
    @Bean
    fun socialIdTokenVerifier(): SocialIdTokenVerifier {
        val audiences = mapOf(SocialProvider.GOOGLE to properties.google.clientId)
        val decoders =
            SocialProvider.entries.associateWith { provider ->
                NimbusJwtDecoder.withJwkSetUri(provider.jwkSetUri).build().apply {
                    setJwtValidator(SocialIdTokenVerifier.validatorFor(provider, audiences.getValue(provider)))
                }
            }
        return SocialIdTokenVerifier(decoders)
    }

    private fun secretKey(): SecretKey = SecretKeySpec(properties.jwtSecret.toByteArray(), "HmacSHA256")

    /**
     * 토큰의 sub(users.id)가 탈퇴하지 않은 사용자를 가리키는지 확인하는 규칙. 서명·만료를 통과한 토큰만 여기까지 오므로
     * 요청마다 DB 조회가 한 번 늘지만, 탈퇴 직후 30분(access 수명) 동안 남의 데이터를 계속 읽고 쓰는 구멍을 막는다.
     * 실패하면 Spring Security 가 다른 토큰 오류와 똑같이 401 로 답한다(앱은 재발급 → 실패 → 로그인 화면).
     */
    private fun activeUserValidator(userRepository: UserRepository): OAuth2TokenValidator<Jwt> =
        OAuth2TokenValidator { jwt ->
            // 우리가 서명한 토큰의 sub 는 항상 UUID 지만, 형식이 깨진 경우까지 500 이 아니라 401 로 끝내기 위해 안전하게 읽는다.
            val userId = runCatching { UUID.fromString(jwt.subject) }.getOrNull()
            if (userId != null && userRepository.existsByIdAndDeletedAtIsNull(userId)) {
                OAuth2TokenValidatorResult.success()
            } else {
                OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "탈퇴했거나 없는 사용자의 토큰", null))
            }
        }
}
