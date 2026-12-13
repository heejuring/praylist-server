/*
 * 파일 목적: 구글 로그인 한 번의 흐름(ID 토큰 검증 → 사용자 찾기 또는 가입 → 우리 토큰 발급)을 묶는다.
 *
 * 이 파일이 존재하는 이유:
 *  - 컨트롤러는 HTTP만, [SocialIdTokenVerifier]는 토큰 검증만, [TokenService]는 토큰 발급만 안다.
 *    "처음 온 사람이면 가입시키고 @아이디를 만들어 준다", "탈퇴 유예 중이면 되살린다" 같은 업무 규칙은
 *    이 서비스 한곳에 둔다. (기획서 02 "로그인", 07 "인증", 11 "데이터·탈퇴")
 */
package com.praylist.server.auth

import com.praylist.server.user.User
import com.praylist.server.user.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Clock

/**
 * 소셜 로그인 서비스.
 *
 * @param verifier 구글 ID 토큰 검증기.
 * @param userRepository 사용자 저장소.
 * @param tokenService 우리 토큰 발급기.
 * @param clock 가입·로그인 시각 기록용.
 */
@Service
class AuthService(
    private val verifier: SocialIdTokenVerifier,
    private val userRepository: UserRepository,
    private val tokenService: TokenService,
    private val clock: Clock,
) {
    private val random = SecureRandom()

    /**
     * 소셜 ID 토큰으로 로그인한다. 처음 보는 계정이면 그 자리에서 가입시킨다(별도 회원가입 화면 없음).
     * 탈퇴 유예(30일) 중인 계정이 다시 로그인하면 탈퇴를 취소하고 그대로 쓴다.
     *
     * @param provider 로그인한 회사.
     * @param idToken 회사가 앱에 준 ID 토큰.
     * @return 우리 토큰 한 쌍과 사용자.
     * @throws InvalidSocialTokenException ID 토큰이 유효하지 않을 때.
     */
    @Transactional
    fun login(provider: SocialProvider, idToken: String): IssuedTokens {
        val identity = verifier.verify(provider, idToken)
        val now = clock.instant()
        val user =
            userRepository.findByGoogleSub(identity.providerUserId)
                ?: User(
                    googleSub = identity.providerUserId,
                    email = identity.email ?: "",
                    handle = newHandle(identity.email),
                    displayName = identity.displayName ?: DEFAULT_DISPLAY_NAME,
                    avatarUrl = identity.avatarUrl,
                    reminderEnabled = true,
                    reminderTime = User.DEFAULT_REMINDER_TIME,
                    notifPrefs = "{}",
                    createdAt = now,
                    updatedAt = now,
                    deletedAt = null,
                )
        // 이메일·사진은 구글 계정에서 바뀔 수 있으므로 로그인할 때마다 최신 값으로 맞춘다.
        // 닉네임(displayName)은 사용자가 앱에서 직접 고칠 수 있으므로 첫 가입 때만 구글 값을 쓴다.
        identity.email?.let { user.email = it }
        identity.avatarUrl?.let { user.avatarUrl = it }
        user.deletedAt = null // 탈퇴 유예 중 재로그인 = 탈퇴 취소
        user.updatedAt = now
        return tokenService.issue(userRepository.save(user))
    }

    /**
     * 가입할 때 쓸 @아이디를 만든다. 이메일 앞부분을 소문자·영숫자·밑줄로 정리해 쓰고,
     * 이미 누가 쓰고 있으면 숫자 꼬리를 붙인다. 이메일이 없거나 정리 결과가 너무 짧으면 `user_` + 난수.
     * 사용자는 마이 화면(S11)에서 언제든 바꿀 수 있으므로 여기서는 "유효하고 유일한 값"만 보장한다.
     *
     * @param email 구글 이메일. 없을 수 있다.
     * @return V1 마이그레이션의 형식 규칙(소문자 영숫자·밑줄 3~30자)을 만족하는, 아직 아무도 쓰지 않는 아이디.
     */
    internal fun newHandle(email: String?): String {
        val base =
            email
                ?.substringBefore('@')
                ?.lowercase()
                ?.replace(Regex("[^a-z0-9_]"), "")
                ?.take(HANDLE_BASE_MAX)
                ?.takeIf { it.length >= HANDLE_MIN }
                ?: "user_${randomSuffix()}"
        var candidate = base
        var attempt = 0
        while (userRepository.existsByHandleIgnoreCase(candidate)) {
            attempt++
            // 꼬리를 붙여도 30자를 넘지 않도록 앞부분을 잘라 낸다.
            val suffix = if (attempt <= HANDLE_SEQUENTIAL_TRIES) attempt.toString() else randomSuffix()
            candidate = base.take(HANDLE_BASE_MAX - suffix.length) + suffix
        }
        return candidate
    }

    private fun randomSuffix(): String =
        buildString {
            repeat(RANDOM_SUFFIX_LENGTH) { append(SUFFIX_ALPHABET[random.nextInt(SUFFIX_ALPHABET.length)]) }
        }

    /** 아이디 생성 규칙 상수. */
    companion object {
        /** 구글 계정에 이름이 없을 때의 닉네임. */
        const val DEFAULT_DISPLAY_NAME = "기도하는 사람"
        private const val HANDLE_MIN = 3
        private const val HANDLE_BASE_MAX = 24
        private const val HANDLE_SEQUENTIAL_TRIES = 20
        private const val RANDOM_SUFFIX_LENGTH = 6
        private const val SUFFIX_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    }
}
