#!/usr/bin/env bash
# /srv/keiri/.env の IMAGE_TAG の版でアプリを起動・入れ替える。通常は GitHub Actions の Deploy が
# ci-deploy.sh 経由で実行する（main へのマージで自動）。データは消えない:
#   - 帳簿 DB と証憑は永続ディスク上のフォルダ（$DATA_DIR）にあり、コンテナを作り直しても残る
#   - コンテナは作り直すだけで、ボリュームやフォルダは消さない（docker compose down -v は使わない）
#   - DB が動いていれば、入れ替える前に必ず Cloud Storage へバックアップする。失敗したらデプロイを中止する
#   手で実行（今の .env の版を起動し直す）: sudo /opt/aoiro-keiri/deploy/gcp/deploy.sh
set -euo pipefail
cd "$(dirname "$0")"
source ./common.sh

# 先にイメージを取ってくる（取れなければ、今動いているものには触らずに中止）
dc pull

if db_running; then
  ./backup-to-gcs.sh predeploy
else
  echo "DB がまだ動いていないので、デプロイ前のバックアップは省略します（初回の起動）"
fi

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
