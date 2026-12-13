#!/usr/bin/env bash
# 파일 목적: 운영 DB 를 매일 덤프해 Cloudflare R2 에 올리고 7일보다 오래된 백업을 지운다(기획서 07 "운영 · 백업").
#
# 설치(VM 에서 한 번):
#   chmod +x backup.sh
#   crontab -e  →  30 4 * * * /home/ubuntu/praylist-server/deploy/backup.sh >> /home/ubuntu/praylist-backup.log 2>&1
#   (서버의 새벽 4시 정리 작업(CleanupService)이 끝난 뒤인 4시 30분에 돈다.)
# 필요한 것: docker, deploy/.env 의 R2_* 값. rclone 은 컨테이너로 실행하므로 따로 설치하지 않는다.
# 복구: R2 에서 파일을 받아  gunzip -c 파일.sql.gz | docker compose -f docker-compose.prod.yml exec -T postgres psql -U praylist -d praylist
# 주의: 사진·영상 파일은 이 백업에 들어가지 않는다. R2 모드면 R2 버킷 자체가 보관소이고, local 모드면 media 볼륨을 따로 보관해야 한다.
set -euo pipefail
cd "$(dirname "$0")"
set -a; source .env; set +a

# 덤프에는 모든 사용자 데이터가 들어 있다. 나만 읽을 수 있는 임시 폴더(0700)에 만들고, 끝나면(실패해도) 지운다.
umask 077
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

STAMP=$(date +%Y%m%d-%H%M)
FILE="praylist-$STAMP.sql.gz"
docker compose -f docker-compose.prod.yml exec -T postgres pg_dump -U "$DB_USER" -d praylist | gzip > "$WORK/$FILE"

# rclone 을 환경 변수만으로 R2(S3 호환)에 연결한다. 설정 파일을 VM 에 남기지 않는다.
# 비밀값은 `-e 이름` 형태로 현재 환경에서 물려받게 해, `ps` 로 보이는 명령줄에 키가 찍히지 않게 한다.
export RCLONE_CONFIG_R2_TYPE=s3
export RCLONE_CONFIG_R2_PROVIDER=Cloudflare
export RCLONE_CONFIG_R2_ACCESS_KEY_ID="$R2_ACCESS_KEY_ID"
export RCLONE_CONFIG_R2_SECRET_ACCESS_KEY="$R2_SECRET_ACCESS_KEY"
export RCLONE_CONFIG_R2_ENDPOINT="https://$R2_ACCOUNT_ID.r2.cloudflarestorage.com"
RCLONE_ENV=(
  -e RCLONE_CONFIG_R2_TYPE
  -e RCLONE_CONFIG_R2_PROVIDER
  -e RCLONE_CONFIG_R2_ACCESS_KEY_ID
  -e RCLONE_CONFIG_R2_SECRET_ACCESS_KEY
  -e RCLONE_CONFIG_R2_ENDPOINT
)
docker run --rm -v "$WORK:/backup:ro" "${RCLONE_ENV[@]}" rclone/rclone copy "/backup/$FILE" "r2:$R2_BACKUP_BUCKET/"
docker run --rm "${RCLONE_ENV[@]}" rclone/rclone delete "r2:$R2_BACKUP_BUCKET/" --min-age 7d
echo "$(date -Is) 백업 완료: $FILE"
