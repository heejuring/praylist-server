/*
 * 파일 목적: 푸시 발송 추상화. 기본(LogPushSender)은 로그만 남기고, FCM 서비스 계정 파일이 설정되면 FcmPushSender 가
 * Firebase Cloud Messaging HTTP v1 API 로 실제 푸시를 보낸다(PushConfig 가 고른다).
 *
 * 설계: 알림의 "원본"은 DB 행(notifications)이고 푸시는 보너스다. 그래서 발송 실패는 예외로 올리지 않고 결과만 돌려준다.
 */
package com.praylist.server.notification

import com.google.auth.oauth2.GoogleCredentials
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.json.JsonMapper
import java.io.File

/** 푸시 한 건의 내용. */
data class PushMessage(
    /** 제목(앱 이름 등). */
    val title: String,
    /** 본문 한 줄. */
    val body: String,
    /** 앱이 탭 동작에 쓰는 부가 데이터(kind, prayerId). */
    val data: Map<String, String>,
)

/** 푸시 발송기. */
interface PushSender {
    /**
     * 여러 폰에 같은 메시지를 보낸다.
     *
     * @param tokens 받을 폰들의 FCM 토큰.
     * @param message 내용.
     * @return 더는 유효하지 않아 지워야 할 토큰들(앱 삭제·재설치 등).
     */
    fun send(tokens: List<String>, message: PushMessage): List<String>
}

/** 개발용: 보내는 대신 로그만 남긴다. */
class LogPushSender : PushSender {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun send(tokens: List<String>, message: PushMessage): List<String> {
        if (tokens.isNotEmpty()) log.info("push(log only) to {} device(s): {}", tokens.size, message.body)
        return emptyList()
    }
}

/**
 * FCM HTTP v1 발송기.
 *
 * @param serviceAccountFile Firebase 콘솔에서 받은 서비스 계정 JSON 파일.
 * @param jsonMapper project_id 를 읽고 요청 본문을 만든다.
 * @param restClient HTTP 클라이언트(테스트에서 바꿔 끼울 수 있게 주입).
 */
class FcmPushSender(
    serviceAccountFile: File,
    private val jsonMapper: JsonMapper,
    private val restClient: RestClient = RestClient.create(),
) : PushSender {
    private val log = LoggerFactory.getLogger(javaClass)
    private val credentials: GoogleCredentials =
        serviceAccountFile.inputStream().use { GoogleCredentials.fromStream(it).createScoped(listOf(SCOPE)) }
    private val endpoint: String

    init {
        val projectId = jsonMapper.readTree(serviceAccountFile).get("project_id")?.asString()
        require(!projectId.isNullOrBlank()) { "서비스 계정 파일에 project_id 가 없다: $serviceAccountFile" }
        endpoint = "https://fcm.googleapis.com/v1/projects/$projectId/messages:send"
    }

    override fun send(tokens: List<String>, message: PushMessage): List<String> {
        if (tokens.isEmpty()) return emptyList()
        credentials.refreshIfExpired()
        val bearer = credentials.accessToken?.tokenValue ?: return emptyList<String>().also { log.warn("FCM 액세스 토큰을 받지 못했다") }
        return tokens.filter { token -> !sendOne(token, message, bearer) }
    }

    /** @return 성공 또는 일시 오류면 true, 토큰이 죽어서 지워야 하면 false. */
    private fun sendOne(token: String, message: PushMessage, bearer: String): Boolean {
        val payload =
            mapOf(
                "message" to
                    mapOf(
                        "token" to token,
                        "notification" to mapOf("title" to message.title, "body" to message.body),
                        "data" to message.data,
                        "android" to mapOf("priority" to "high"),
                    ),
            )
        return try {
            restClient
                .post()
                .uri(endpoint)
                .header("Authorization", "Bearer $bearer")
                .contentType(MediaType.APPLICATION_JSON)
                .body(jsonMapper.writeValueAsString(payload))
                .retrieve()
                .toBodilessEntity()
            true
        } catch (e: RestClientResponseException) {
            // 404 UNREGISTERED / 400 INVALID_ARGUMENT(잘못된 토큰) → 토큰 폐기. 그 외(5xx, 429)는 일시 오류로 보고 둔다.
            val dead = e.statusCode.value() == HTTP_NOT_FOUND || e.responseBodyAsString.contains("UNREGISTERED")
            log.warn("FCM send failed ({}): {}", e.statusCode, e.responseBodyAsString.take(LOG_BODY_MAX))
            !dead
        }
    }

    private companion object {
        const val SCOPE = "https://www.googleapis.com/auth/firebase.messaging"
        const val HTTP_NOT_FOUND = 404
        const val LOG_BODY_MAX = 300
    }
}
