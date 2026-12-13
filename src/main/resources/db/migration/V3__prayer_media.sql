-- ============================================================================
-- V3__prayer_media.sql
-- 목적: 기도제목에 붙는 사진·영상(prayer_media)을 만든다. (기획서 06 "DB 설계", P1 기능 "사진/영상 첨부")
--
-- 설계 핵심:
--   - 파일 자체는 DB 에 넣지 않는다. 저장소(로컬 디스크 또는 Cloudflare R2)의 열쇠(storage_key)만 둔다.
--     파일을 DB 에 넣으면 백업·복제가 느려지고 무료 DB 용량(Oracle Free 20GB)이 금방 찬다.
--   - 두 단계 업로드: 앱이 "올릴게요"(pending 행 생성 + 업로드 주소 발급) → 파일을 저장소에 직접 PUT →
--     "다 올렸어요"(ready). 응답에는 ready 인 것만 실린다. pending 으로 남은 행은 올리다 끊긴 것이다.
--   - storage_key 는 추측 불가능한 난수라 공개 URL 자체가 열쇠 역할을 한다(비공개 기도제목의 사진도 URL 을 아는
--     사람만 볼 수 있다는 뜻이며, 앱은 그 URL 을 볼 권한이 있는 사람에게만 내려 준다).
-- ============================================================================

CREATE TABLE prayer_media (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    prayer_id     UUID         NOT NULL REFERENCES prayers (id) ON DELETE CASCADE,
    kind          VARCHAR(5)   NOT NULL,
    storage_key   VARCHAR(120) NOT NULL UNIQUE,
    content_type  VARCHAR(100) NOT NULL,
    size_bytes    BIGINT       NOT NULL,
    status        VARCHAR(8)   NOT NULL DEFAULT 'pending',
    sort_order    INTEGER      NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_prayer_media_kind   CHECK (kind IN ('image', 'video')),
    CONSTRAINT ck_prayer_media_status CHECK (status IN ('pending', 'ready')),
    CONSTRAINT ck_prayer_media_size   CHECK (size_bytes > 0)
);

COMMENT ON TABLE  prayer_media              IS '기도제목에 붙은 사진·영상. 파일은 저장소에, 여기엔 열쇠와 상태만.';
COMMENT ON COLUMN prayer_media.prayer_id    IS '붙은 기도제목. 기도제목이 하드 삭제되면 함께 지워진다.';
COMMENT ON COLUMN prayer_media.kind         IS 'image 또는 video. content_type 의 앞부분과 일치해야 한다.';
COMMENT ON COLUMN prayer_media.storage_key  IS '저장소 안의 경로(난수). 공개 URL 은 이 값으로 만든다.';
COMMENT ON COLUMN prayer_media.content_type IS '앱이 알려 준 MIME 타입(image/jpeg 등). 업로드 때 같은 값을 보내야 한다.';
COMMENT ON COLUMN prayer_media.size_bytes   IS '앱이 알려 준 파일 크기. 업로드 본문 크기와 같아야 ready 가 된다.';
COMMENT ON COLUMN prayer_media.status       IS 'pending=업로드 주소만 발급됨, ready=파일이 저장소에 있음. 응답엔 ready 만.';
COMMENT ON COLUMN prayer_media.sort_order   IS '기도제목 안에서의 표시 순서(앱이 붙인 순서).';

-- 기도제목 상세·목록에서 "이 기도제목의 ready 미디어"를 한 번에 읽는다.
CREATE INDEX ix_prayer_media_prayer ON prayer_media (prayer_id, sort_order);
