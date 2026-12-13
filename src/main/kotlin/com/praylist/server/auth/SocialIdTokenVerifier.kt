/*
 * 파일 목적: 앱이 보낸 구글 ID 토큰이 진짜인지, 우리 앱용인지 서버가 직접 확인한다.
 *
 * 이 파일이 존재하는 이유:
 *  - 앱이 "나는 구글 회원 123번이야"라고 말하는 것만 믿으면 누구나 남의 계정으로 로그인할 수 있다.
 *    ID 토큰은 구글이 개인키로 서명한 JWT이므로, 공개키로 서명을 확인하면 위조를 막을 수 있다.
 *  - 확인 항목(구글 문서): 서명, 발급자(iss), 대상 앱(aud), 만료(exp).
 *  - 기획서 07 "인증": 소셜 토큰은 서버가 직접 검증한다(Firebase 등 중개 서비스 없음).
 */
package com.praylist.server.auth

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtValidators

/**
 * ID 토큰 검증에 성공했을 때 얻는 사용자 정보.
 *
 * @property provider 로그인한 회사.
 * @property providerUserId 그 회사의 불변 회원번호(ID 토큰의 `sub`). users.google_sub 와 매칭하는 키다.
 * @property email 계정 이메일. 구글은 `email` 클레임으로 준다. 없으면 null.
 * @property displayName 표시 이름(`name` 클레임). 없으면 null.
 * @property avatarUrl 프로필 사진 주소(`picture` 클레임). 없으면 null.
 */
data class SocialIdentity(
    val provider: SocialProvider,
    val providerUserId: String,
    val email: String?,
    val displayName: String?,
    val avatarUrl: String?,
)

/** ID 토큰이 위조됐거나, 만료됐거나, 다른 앱용이라 받아들일 수 없을 때 던진다. 컨트롤러에서 401로 바뀐다. */
class InvalidSocialTokenException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * 회사별 JWT 디코더로 ID 토큰을 검증한다.
 *
 * 디코더는 [AuthConfig]가 회사별 공개키 주소와 [validatorFor] 규칙으로 만들어 넣는다.
 * 테스트는 같은 규칙에 테스트용 공개키를 붙인 디코더를 넣어, 네트워크 없이 검증 로직 전체를 확인한다.
 *
 * @param decoders 회사별 디코더. 지원하는 모든 [SocialProvider]가 들어 있어야 한다.
 */
class SocialIdTokenVerifier(
    private val decoders: Map<SocialProvider, JwtDecoder>,
) {
    /**
     * ID 토큰을 검증하고 사용자 정보를 꺼낸다.
     *
     * @param provider 앱이 로그인한 회사(URL에서 결정).
     * @param idToken 회사가 앱에 준 ID 토큰 원문.
     * @return 검증된 사용자 정보.
     * @throws InvalidSocialTokenException 서명·발급자·대상·만료 중 하나라도 맞지 않을 때.
     */
    fun verify(provider: SocialProvider, idToken: String): SocialIdentity {
        val decoder = decoders.getValue(provider)
        val jwt =
            try {
                decoder.decode(idToken)
            } catch (e: JwtException) {
                throw InvalidSocialTokenException("${provider.pathValue} ID 토큰 검증 실패", e)
            }
        val subject = jwt.subject ?: throw InvalidSocialTokenException("${provider.pathValue} ID 토큰에 sub가 없음")
        return SocialIdentity(
            provider = provider,
            providerUserId = subject,
            email = jwt.getClaimAsString("email")?.take(EMAIL_MAX_LENGTH),
            displayName = jwt.getClaimAsString("name")?.take(NAME_MAX_LENGTH),
            avatarUrl = jwt.getClaimAsString("picture"),
        )
    }

    /** 검증 규칙 생성 도우미와 상수. */
    companion object {
        /** users.display_name 컬럼 길이(VARCHAR(50)). 이보다 긴 이름은 잘라서 저장한다. */
        const val NAME_MAX_LENGTH = 50

        /** users.email 컬럼 길이(VARCHAR(320)). */
        const val EMAIL_MAX_LENGTH = 320

        /**
         * 한 회사의 ID 토큰 검증 규칙을 만든다. 서명 검증은 디코더가, 나머지는 이 규칙이 맡는다.
         *
         * @param provider 대상 회사. 허용 발급자 목록을 여기서 가져온다.
         * @param audience 우리 앱의 식별자(구글 웹 클라이언트 ID). 토큰의 `aud`에 들어 있어야 한다.
         * @return 만료(exp·nbf, 기본 60초 시계 오차 허용) + 발급자 + 대상 검사를 모두 통과해야 하는 규칙.
         */
        fun validatorFor(provider: SocialProvider, audience: String): OAuth2TokenValidator<Jwt> =
            DelegatingOAuth2TokenValidator(
                JwtValidators.createDefault(),
                // iss는 문자열로 읽는다. 구글의 "accounts.google.com"은 URL 형식이 아니라 jwt.issuer(URL 변환)로 읽으면 실패한다.
                // 클레임이 아예 없는 토큰도 여기서 거절되도록 JwtClaimValidator 대신 직접 검사한다.
                OAuth2TokenValidator<Jwt> { jwt ->
                    val issuerOk = jwt.getClaimAsString("iss") in provider.issuers
                    val audienceOk = jwt.audience?.contains(audience) == true
                    if (issuerOk && audienceOk) {
                        OAuth2TokenValidatorResult.success()
                    } else {
                        OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "iss 또는 aud 불일치", null))
                    }
                },
            )
    }
}
