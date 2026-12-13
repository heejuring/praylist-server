/*
 * 파일 목적: 사진·영상 첨부의 업무 규칙 — 업로드 티켓 발급, 완료 확인, 삭제, 기도제목 응답에 실을 목록 만들기.
 *
 * 흐름(기획서 07 "사진·영상 업로드"):
 *   1) 앱: POST /prayers/{id}/media {kind, contentType, sizeBytes}  → 서버: 검사 후 pending 행 + 업로드 URL
 *   2) 앱: 그 URL 에 파일 PUT (서버를 거치지 않거나, local 모드면 MediaUploadController)
 *   3) 앱: POST /prayers/{id}/media/{mediaId}/complete                → 서버: 저장소에 파일이 있는지 확인하고 ready
 * 권한: 기도제목 주인만 붙이고 뗄 수 있다. 남의 것은 기도제목과 같은 규칙으로 404.
 */
package com.praylist.server.media

import com.praylist.server.prayer.Prayer
import com.praylist.server.prayer.PrayerAccessPolicy
import com.praylist.server.prayer.PrayerRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.security.SecureRandom
import java.time.Clock
import java.util.HexFormat
import java.util.UUID

/**
 * 미디어 서비스.
 *
 * @param mediaRepository prayer_media.
 * @param prayerRepository 기도제목(주인 확인).
 * @param accessPolicy 권한 규칙.
 * @param storage 파일 저장소(local/r2).
 * @param props 크기·개수 상한.
 * @param clock 생성 시각.
 */
@Service
class MediaService(
    private val mediaRepository: PrayerMediaRepository,
    private val prayerRepository: PrayerRepository,
    private val accessPolicy: PrayerAccessPolicy,
    private val storage: MediaStorage,
    private val props: MediaProperties,
    private val clock: Clock,
) {
    private val random = SecureRandom()

    /**
     * 업로드 티켓을 만든다. 종류·타입·크기·개수를 검사하고 pending 행을 남긴다.
     *
     * @param userId 요청한 사람(주인이어야 한다).
     * @param prayerId 붙일 기도제목.
     * @param request 종류·MIME·크기.
     * @return 행 ID 와 업로드 URL.
     * @throws ResponseStatusException 400(타입·크기·개수 위반), 404(기도제목 없음/권한 없음).
     */
    @Transactional
    fun createUpload(userId: UUID, prayerId: UUID, request: CreateUploadRequest): UploadTicketResponse {
        val prayer = modifiableOr404(userId, prayerId)
        val contentType = request.contentType.trim().lowercase()
        val count = mediaRepository.countByPrayerId(prayerId)
        rejectionReason(request, contentType, count)?.let { throw ResponseStatusException(HttpStatus.BAD_REQUEST, it) }

        val key = newStorageKey(prayer, request.kind)
        val media =
            mediaRepository.save(
                PrayerMedia(
                    prayerId = prayerId,
                    kind = request.kind,
                    storageKey = key,
                    contentType = contentType,
                    sizeBytes = request.sizeBytes,
                    status = MediaStatus.PENDING,
                    sortOrder = count.toInt(),
                    createdAt = clock.instant(),
                ),
            )
        val id = requireNotNull(media.id)
        return UploadTicketResponse(id, storage.uploadUrl(id.toString(), key, contentType, request.sizeBytes))
    }

    /**
     * 업로드 완료 확인. 저장소에 선언한 크기의 파일이 있어야 ready 가 된다. 이미 ready 면 그대로 둔다(멱등).
     *
     * @param userId 요청한 사람.
     * @param prayerId 기도제목.
     * @param mediaId 미디어.
     * @return ready 가 된 미디어.
     * @throws ResponseStatusException 404(없음/권한 없음), 409(파일이 아직 저장소에 없음).
     */
    @Transactional
    fun complete(userId: UUID, prayerId: UUID, mediaId: UUID): MediaResponse {
        modifiableOr404(userId, prayerId)
        val media = mediaOr404(prayerId, mediaId)
        if (media.status != MediaStatus.READY) {
            if (!storage.exists(media.storageKey, media.sizeBytes)) throw ResponseStatusException(HttpStatus.CONFLICT, "파일이 아직 올라오지 않았다")
            media.status = MediaStatus.READY
        }
        return toResponse(media)
    }

    /**
     * 미디어를 떼고 파일을 지운다. 없어도 204(멱등).
     *
     * @param userId 요청한 사람.
     * @param prayerId 기도제목.
     * @param mediaId 미디어.
     */
    @Transactional
    fun delete(userId: UUID, prayerId: UUID, mediaId: UUID) {
        modifiableOr404(userId, prayerId)
        val media = mediaRepository.findById(mediaId).orElse(null)?.takeIf { it.prayerId == prayerId } ?: return
        mediaRepository.delete(media)
        storage.delete(media.storageKey)
    }

    /**
     * local 모드 업로드 엔드포인트가 부른다: 파일을 받아 저장했으니 ready 로.
     *
     * @param mediaId 미디어.
     * @return 행. 없으면 null.
     */
    @Transactional
    fun markReady(mediaId: UUID): PrayerMedia? = mediaRepository.findById(mediaId).orElse(null)?.also { it.status = MediaStatus.READY }

    /**
     * @param mediaId 미디어.
     * @return pending 행. 업로드 엔드포인트가 요청과 대조할 때 쓴다.
     */
    @Transactional(readOnly = true)
    fun pending(mediaId: UUID): PrayerMedia? = mediaRepository.findById(mediaId).orElse(null)?.takeIf { it.status == MediaStatus.PENDING }

    /**
     * 기도제목 응답에 실을 ready 미디어 목록. 여러 기도제목을 한 번에 조회해 N+1 을 피한다.
     *
     * @param prayerIds 기도제목들.
     * @return 기도제목 ID → 미디어 목록(표시 순서).
     */
    @Transactional(readOnly = true)
    fun readyMediaByPrayer(prayerIds: Collection<UUID>): Map<UUID, List<MediaResponse>> {
        if (prayerIds.isEmpty()) return emptyMap()
        return mediaRepository
            .findAllByPrayerIdInAndStatus(prayerIds, MediaStatus.READY)
            .sortedWith(compareBy({ it.sortOrder }, { it.createdAt }))
            .groupBy({ it.prayerId }, ::toResponse)
    }

    /** 티켓 요청이 규칙에 어긋나면 그 이유, 괜찮으면 null. */
    private fun rejectionReason(request: CreateUploadRequest, contentType: String, count: Long): String? {
        val limit = if (request.kind == MediaKind.IMAGE) props.maxImageSize else props.maxVideoSize
        return when {
            !contentType.startsWith(request.kind.contentTypePrefix) -> "contentType 이 kind 와 맞지 않는다"
            request.sizeBytes > limit.toBytes() -> "파일이 너무 크다(최대 ${limit.toMegabytes()}MB)"
            count >= props.maxPerPrayer -> "기도제목 하나에 최대 ${props.maxPerPrayer}개까지"
            else -> null
        }
    }

    private fun toResponse(media: PrayerMedia) =
        MediaResponse(requireNotNull(media.id), media.kind, storage.publicUrl(media.storageKey), media.contentType, media.sizeBytes)

    /** 저장소 경로: `{주인}/{기도제목}/{난수}.{확장자}`. 폴더로 나누면 운영에서 사람별 정리가 쉽다. */
    private fun newStorageKey(prayer: Prayer, kind: MediaKind): String {
        val bytes = ByteArray(RANDOM_BYTES).also(random::nextBytes)
        val ext = if (kind == MediaKind.IMAGE) "img" else "vid"
        return "${prayer.owner.id}/${prayer.id}/${HexFormat.of().formatHex(bytes)}.$ext"
    }

    private fun modifiableOr404(userId: UUID, prayerId: UUID): Prayer {
        val prayer = prayerRepository.findById(prayerId).orElse(null) ?: throw notFound()
        if (!accessPolicy.canModify(userId, prayer)) throw notFound()
        return prayer
    }

    private fun mediaOr404(prayerId: UUID, mediaId: UUID): PrayerMedia =
        mediaRepository.findById(mediaId).orElse(null)?.takeIf { it.prayerId == prayerId } ?: throw notFound()

    private fun notFound() = ResponseStatusException(HttpStatus.NOT_FOUND)

    private companion object {
        /** 저장 키 난수 길이(바이트). 16바이트 = 128비트, 추측 불가능. */
        const val RANDOM_BYTES = 16
    }
}
