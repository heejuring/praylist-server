/*
 * 파일 목적: 설정값(praylist.media.storage)에 따라 저장소 구현을 고르고, local 모드의 다운로드 경로(/media/ 이하)를 정적 파일로 연다.
 */
package com.praylist.server.media

import com.praylist.server.auth.AuthProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.nio.file.Path
import java.time.Clock

/**
 * 미디어 저장소 빈 구성.
 *
 * @param props 미디어 설정.
 */
@Configuration
@EnableConfigurationProperties(MediaProperties::class)
class MediaConfig(
    private val props: MediaProperties,
) : WebMvcConfigurer {
    /**
     * @param auth JWT 비밀키를 local 업로드 URL 서명에도 쓴다(키를 하나 더 관리하지 않기 위해).
     * @param clock 만료 시각.
     * @return 설정에 맞는 저장소.
     */
    @Bean
    fun mediaStorage(auth: AuthProperties, clock: Clock): MediaStorage =
        when (props.storage) {
            "local" -> {
                val dir = Path.of(props.local.dir).toAbsolutePath().normalize()
                LocalMediaStorage(dir, props.publicBaseUrl.trimEnd('/'), auth.jwtSecret, clock)
            }
            "r2" -> {
                require(props.r2.accountId.isNotBlank() && props.r2.bucket.isNotBlank()) { "praylist.media.r2.* 설정이 비었다" }
                R2MediaStorage(props.r2)
            }
            else -> error("praylist.media.storage 는 local 또는 r2 여야 한다: ${props.storage}")
        }

    /** local 모드: /media/ 이하 경로를 디스크 폴더에 연결한다. 키가 난수라 캐시를 길게 둬도 안전하다. */
    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        if (props.storage == "local") {
            val dir = Path.of(props.local.dir).toAbsolutePath().normalize()
            registry
                .addResourceHandler("/media/**")
                .addResourceLocations(dir.toUri().toString())
                .setCachePeriod(ONE_YEAR_SECONDS)
        }
    }

    private companion object {
        const val ONE_YEAR_SECONDS = 365 * 24 * 60 * 60
    }
}
