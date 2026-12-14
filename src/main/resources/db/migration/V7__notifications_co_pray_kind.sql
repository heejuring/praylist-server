-- 알림 종류에 co_pray 추가: 친구가 내 기도제목을 "함께 기도하기"로 가져갔을 때 원본 주인에게 가는 알림.
-- (prayed 는 그 뒤 사본에 매일 체크할 때, co_pray 는 처음 가져간 순간.)
ALTER TABLE notifications DROP CONSTRAINT ck_notifications_kind;
ALTER TABLE notifications
    ADD CONSTRAINT ck_notifications_kind
        CHECK (kind IN ('prayed', 'answered', 'comment', 'friend_request', 'friend_accepted', 'co_pray'));
