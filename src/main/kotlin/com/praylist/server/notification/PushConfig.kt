/*
 * 파일 목적: 푸시 설정(`praylist.push`)과 PushSender 빈 선택.
 *   - FCM_SERVICE_ACCOUNT_FILE 이 비어 있으면(개발·CI) 로그만 남기는 LogPushSender.
 *   - 파일 경로가 있으면 FcmPushSender. 파일이 없으면 기동 때 바로 실패해서 설정 실수를 일찍 알린다.
 */
package com.praylist.server.notification

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.json.JsonMapper
import java.io.File

/**
 * `praylist.push` 설정.
 *
 * @property fcm FCM 설정.
 */
@ConfigurationProperties(prefix = "praylist.push")
data class PushProperties(
    val fcm: Fcm = Fcm(),
) {
    /**
     * Firebase Cloud Messaging.
     *
     * @property serviceAccountFile 서비스 계정 JSON 경로. 비어 있으면 FCM 을 쓰지 않는다.
     */
    data class Fcm(
        val serviceAccountFile: String = "",
    )
}

/** PushSender 빈 구성. */
@Configuration
@EnableConfigurationProperties(PushProperties::class)
class PushConfig {
    /**
     * @param props 설정.
     * @param jsonMapper Jackson.
     * @return 설정에 맞는 발송기.
     */
    @Bean
    fun pushSender(props: PushProperties, jsonMapper: JsonMapper): PushSender {
        val path = props.fcm.serviceAccountFile.trim()
        if (path.isEmpty()) return LogPushSender()
        val file = File(path)
        require(file.isFile) { "FCM 서비스 계정 파일을 찾을 수 없다: $path" }
        return FcmPushSender(file, jsonMapper)
    }
}
