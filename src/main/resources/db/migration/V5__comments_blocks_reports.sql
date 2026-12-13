-- ============================================================================
-- V5__comments_blocks_reports.sql
-- 목적: 댓글(comments), 차단(blocks), 신고(reports) 를 만든다. (기획서 05 기능 "댓글", 스토어 정책 필수 항목 "신고·차단")
--
-- 설계 핵심:
--   - 댓글 공개 범위는 두 가지. everyone = 그 기도제목을 볼 수 있는 사람 모두, owner_only = 기도제목 주인과 댓글 작성자만.
--     (기획서의 "댓글 친구 공개" 정의가 미확정이어서, 가장 단순하고 설명 가능한 두 단계로 시작한다.)
--   - 댓글 삭제는 소프트 삭제(deleted_at). 신고 조사 때 원문이 필요할 수 있다.
--   - 차단은 방향이 있다(blocker → blocked). 어느 한쪽이라도 차단했으면 서로의 기도제목·댓글·검색에서 보이지 않는다.
--     차단하면 친구 관계와 함께 기도 연결도 끊는다(BlockService).
--   - 신고는 쌓아 두기만 한다. 처리(검토·제재)는 운영자가 DB 를 보고 한다. 앱에는 읽기 API 가 없다.
-- ============================================================================

CREATE TABLE comments (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    prayer_id   UUID         NOT NULL REFERENCES prayers (id) ON DELETE CASCADE,
    author_id   UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    body        VARCHAR(500) NOT NULL,
    visibility  VARCHAR(10)  NOT NULL DEFAULT 'everyone',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    deleted_at  TIMESTAMPTZ,

    CONSTRAINT ck_comments_visibility CHECK (visibility IN ('everyone', 'owner_only')),
    CONSTRAINT ck_comments_body       CHECK (length(trim(body)) > 0)
);

COMMENT ON TABLE  comments            IS '기도제목 댓글. 소프트 삭제.';
COMMENT ON COLUMN comments.visibility IS 'everyone=기도제목을 볼 수 있는 사람 모두, owner_only=기도제목 주인과 작성자만.';

-- 한 기도제목의 댓글을 오래된 순으로.
CREATE INDEX ix_comments_prayer ON comments (prayer_id, created_at);

CREATE TABLE blocks (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    blocker_id  UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    blocked_id  UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uq_blocks_pair     UNIQUE (blocker_id, blocked_id),
    CONSTRAINT ck_blocks_not_self CHECK (blocker_id <> blocked_id)
);

COMMENT ON TABLE blocks IS '차단. blocker 가 blocked 를 차단. 어느 방향이든 하나 있으면 서로 보이지 않는다.';

-- "나를 차단한 사람" 조회(내가 차단한 사람은 UNIQUE 인덱스가 처리).
CREATE INDEX ix_blocks_blocked ON blocks (blocked_id);

CREATE TABLE reports (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    reporter_id     UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    target_user_id  UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    prayer_id       UUID         REFERENCES prayers (id) ON DELETE SET NULL,
    comment_id      UUID         REFERENCES comments (id) ON DELETE SET NULL,
    reason          VARCHAR(20)  NOT NULL,
    detail          VARCHAR(500),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_reports_reason CHECK (reason IN ('spam', 'abuse', 'inappropriate', 'other'))
);

COMMENT ON TABLE  reports                IS '신고. 운영자가 검토한다(앱에는 읽기 API 없음).';
COMMENT ON COLUMN reports.target_user_id IS '신고 대상 사람(기도제목·댓글 신고면 그 작성자).';
COMMENT ON COLUMN reports.prayer_id      IS '기도제목 신고면 그 기도제목. 삭제되면 NULL.';
COMMENT ON COLUMN reports.comment_id     IS '댓글 신고면 그 댓글. 삭제되면 NULL.';

CREATE INDEX ix_reports_target ON reports (target_user_id, created_at DESC);
