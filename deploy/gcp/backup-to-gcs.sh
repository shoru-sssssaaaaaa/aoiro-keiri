#!/usr/bin/env bash
# 帳簿 DB と証憑を Cloud Storage にバックアップする。cron で毎晩、deploy.sh でデプロイ直前に実行される。
#   使い方: sudo deploy/gcp/backup-to-gcs.sh [ラベル]   （ラベルはファイル名に付く。例: predeploy）
# 保存先（gs://$BACKUP_BUCKET）:
#   db/daily/keiri-日時[-ラベル].dump   毎回。60日で自動削除
#   db/monthly/keiri-日時.dump          毎月1日の分。約8年（3000日）保持（帳簿の保存義務7年のため）
#   receipts/...                        証憑ファイル。追加のみ（証憑はアプリで削除・上書きできないため）
# VM のサービスアカウントはバケットのファイルを削除・上書きできない（乗っ取られても過去のバックアップは消せない）
set -euo pipefail
source "$(dirname "$0")/common.sh"

label="${1:-}"
: "${BACKUP_BUCKET:?$ENV_FILE に BACKUP_BUCKET を設定してください}"
local_dir="$KEIRI_HOME/backups"
mkdir -p "$local_dir"
chmod 700 "$local_dir"

if ! db_running; then
  echo "DB が動いていないのでバックアップできません" >&2
  exit 1
fi

stamp="$(date +%Y%m%d-%H%M%S)"
name="keiri-$stamp${label:+-$label}.dump"
file="$local_dir/$name"
trap 'rm -f "$file.partial"' EXIT

echo "[$(date '+%F %T')] バックアップ開始 ${label}"
dc exec -T db pg_dump -U keiri -d keiri --format=custom > "$file.partial"
# 壊れたダンプを「成功」と扱わないよう、読めるか確かめる
dc exec -T db pg_restore --list < "$file.partial" > /dev/null
mv "$file.partial" "$file"

gcloud storage cp --no-clobber "$file" "gs://$BACKUP_BUCKET/db/daily/$name"
if [[ "$(date +%d)" == "01" && -z "$label" ]]; then
  gcloud storage cp --no-clobber "$file" "gs://$BACKUP_BUCKET/db/monthly/$name"
fi
if [[ -d "$DATA_DIR/receipts" ]]; then
  gcloud storage rsync --recursive --no-clobber "$DATA_DIR/receipts" "gs://$BACKUP_BUCKET/receipts"
fi

# VM 上の控えは7日分だけ残す
find "$local_dir" -name 'keiri-*.dump' -mtime +7 -delete
date '+%F %T' > "$local_dir/last-success"
echo "[$(date '+%F %T')] バックアップ完了: gs://$BACKUP_BUCKET/db/daily/$name"
