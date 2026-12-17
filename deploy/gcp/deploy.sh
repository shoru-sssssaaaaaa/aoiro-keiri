#!/usr/bin/env bash
# 最新版をデプロイする（最初の起動にも使う）。データは消えない:
#   - 帳簿 DB と証憑は永続ディスク上のフォルダ（$DATA_DIR）にあり、コンテナを作り直しても残る
#   - コンテナは作り直すだけで、ボリュームやフォルダは消さない（docker compose down -v は使わない）
#   - DB が動いていれば、入れ替える前に必ず Cloud Storage へバックアップする。失敗したらデプロイを中止する
#   使い方: sudo /opt/aoiro-keiri/deploy/gcp/deploy.sh
#   特定の版に戻す: /srv/keiri/.env の IMAGE_TAG をコミットの SHA にしてから実行
set -euo pipefail
SELF="$(cd "$(dirname "$0")" && pwd)/$(basename "$0")"
cd "$(dirname "$SELF")"

# スクリプトと compose.yml を最新にしてから、新しいスクリプトで続きを実行する
if [[ "${KEIRI_UPDATED:-}" != "1" ]]; then
  git -C ../.. pull --ff-only
  KEIRI_UPDATED=1 exec "$SELF" "$@"
fi

source ./common.sh

if db_running; then
  ./backup-to-gcs.sh predeploy
else
  echo "DB がまだ動いていないので、デプロイ前のバックアップは省略します（初回の起動）"
fi

dc pull
dc up -d --remove-orphans   # DB のスキーマは backend の起動時に自動で更新される
docker image prune -f > /dev/null

echo "起動を待っています..."
for _ in $(seq 1 60); do
  code="$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8000/api/me || true)"
  if [[ "$code" == "200" || "$code" == "401" ]]; then
    echo "デプロイ完了（IMAGE_TAG=${IMAGE_TAG:-latest}）"
    exit 0
  fi
  sleep 5
done
echo "5分待っても起動しませんでした。ログを確認してください: sudo docker compose --env-file $ENV_FILE -f $(pwd)/compose.yml logs backend" >&2
exit 1
