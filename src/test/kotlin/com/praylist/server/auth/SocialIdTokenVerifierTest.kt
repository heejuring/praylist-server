/*
 * 파일 목적: 구글 ID 토큰 검증 규칙(서명·발급자·대상 앱·만료)을 네트워크 없이 확인하는 단위 테스트.
 *
 * 방법: 테스트용 RSA 키로 구글과 같은 모양의 ID 토큰을 직접 만들고, 운영과 같은 검증 규칙
 * (SocialIdTokenVerifier.validatorFor)에 테스트 공개키만 바꿔 끼운 디코더로 검증한다.
 */
package com.praylist.server.auth

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.time.Duration
import java.time.Instant

class SocialIdTokenVerifierTest {
    private val signingKey = RSAKeyGenerator(2048).keyID("test-key").generate()
    private val otherKey = RSAKeyGenerator(2048).keyID("test-key").generate()

    private val verifier =
        SocialIdTokenVerifier(
            mapOf(
                SocialProvider.GOOGLE to
                    NimbusJwtDecoder.withPublicKey(signingKey.toRSAPublicKey()).build().apply {
                        setJwtValidator(SocialIdTokenVerifier.validatorFor(SocialProvider.GOOGLE, GOOGLE_CLIENT_ID))
                    },
            ),
        )

    @Test
    fun `구글 ID 토큰이 올바르면 회원번호·이메일·이름·사진을 꺼낸다`() {
        val token =
            idToken(
                iss = "https://accounts.google.com",
                claims = mapOf("email" to "kim@example.com", "name" to "Kim", "picture" to "https://img/kim.png"),
            )

        val identity = verifier.verify(SocialProvider.GOOGLE, token)

        assertThat(identity).isEqualTo(SocialIdentity(SocialProvider.GOOGLE, "12345", "kim@example.com", "Kim", "https://img/kim.png"))
    }

    @Test
    fun `iss 는 두 가지 형태를 모두 받고, 없는 클레임은 null 이다`() {
        val token = idToken(iss = "accounts.google.com")

        val identity = verifier.verify(SocialProvider.GOOGLE, token)

        assertThat(identity.email).isNull()
        assertThat(identity.displayName).isNull()
        assertThat(identity.avatarUrl).isNull()
    }

    @Test
    fun `다른 앱용 토큰(aud 불일치)은 거절한다`() {
        val token = idToken(iss = "https://accounts.google.com", aud = "someone-elses-client-id")

        assertThatThrownBy { verifier.verify(SocialProvider.GOOGLE, token) }.isInstanceOf(InvalidSocialTokenException::class.java)
    }

    @Test
    fun `발급자가 구글이 아니면 거절한다`() {
        val token = idToken(iss = "https://kauth.kakao.com")

        assertThatThrownBy { verifier.verify(SocialProvider.GOOGLE, token) }.isInstanceOf(InvalidSocialTokenException::class.java)
    }

    @Test
    fun `만료된 토큰은 거절한다`() {
        val token = idToken(iss = "https://accounts.google.com", expiresAt = Instant.now().minus(Duration.ofMinutes(5)))

        assertThatThrownBy { verifier.verify(SocialProvider.GOOGLE, token) }.isInstanceOf(InvalidSocialTokenException::class.java)
    }

    @Test
    fun `다른 키로 서명된(위조된) 토큰은 거절한다`() {
        val token = idToken(iss = "https://accounts.google.com", key = otherKey)

        assertThatThrownBy { verifier.verify(SocialProvider.GOOGLE, token) }.isInstanceOf(InvalidSocialTokenException::class.java)
    }

    private fun idToken(
        iss: String,
        aud: String = GOOGLE_CLIENT_ID,
        claims: Map<String, Any> = emptyMap(),
        expiresAt: Instant = Instant.now().plus(Duration.ofMinutes(5)),
        key: RSAKey = signingKey,
    ): String {
        val claimSet =
            JwtClaimsSet
                .builder()
                .issuer(iss)
                .audience(listOf(aud))
                .subject("12345")
                .issuedAt(expiresAt.minus(Duration.ofHours(1)))
                .expiresAt(expiresAt)
                .claims { it.putAll(claims) }
                .build()
        val header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(key.keyID).build()
        return NimbusJwtEncoder(ImmutableJWKSet(JWKSet(key)))
            .encode(JwtEncoderParameters.from(header, claimSet))
            .tokenValue
    }

    companion object {
        private const val GOOGLE_CLIENT_ID = "test-web-client.apps.googleusercontent.com"
    }
}
