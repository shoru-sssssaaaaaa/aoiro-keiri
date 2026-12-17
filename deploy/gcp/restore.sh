#!/usr/bin/env bash
# Cloud Storage のバックアップから帳簿 DB と証憑を戻す（VM の中で実行）。
#   一覧: sudo gcloud storage ls gs://バケット/db/daily/ gs://バケット/db/monthly/
#   復元: sudo /opt/aoiro-keiri/deploy/gcp/restore.sh gs://バケット/db/daily/keiri-20270105-030000.dump
# 戻す前に、今の状態を「prerestore」としてバックアップする（間違えて戻しても元に戻せる）
set -euo pipefail
source "$(dirname "$0")/common.sh"

src="${1:?戻すダンプの gs:// パスを指定してください}"
if ! db_running; then echo "DB が動いていません。先に deploy.sh で起動してください" >&2; exit 1; fi

read -r -p "今の帳簿を $src の内容で置き換えます。よろしいですか？ [yes/no] " answer
[[ "$answer" == "yes" ]] || { echo "中止しました"; exit 1; }

"$(dirname "$0")/backup-to-gcs.sh" prerestore

tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT
gcloud storage cp "$src" "$tmp"
dc stop backend
dc exec -T db pg_restore -U keiri -d keiri --clean --if-exists --no-owner < "$tmp"
# 証憑は足りないものだけ取り戻す（今あるファイルは消さない）
gcloud storage rsync --recursive --no-clobber "gs://$BACKUP_BUCKET/receipts" "$DATA_DIR/receipts"
dc start backend
echo "復元しました。ブラウザで内容を確認してください"
