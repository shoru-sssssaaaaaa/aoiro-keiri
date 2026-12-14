#!/usr/bin/env bash
# 帳簿（PostgreSQL）と証憑ファイルをバックアップする。
# 青色申告の帳簿・書類は原則7年間の保存が必要です。出力先は別のディスクやクラウドに置いてください。
#   使い方: scripts/backup.sh [出力先ディレクトリ]（既定: ./backups）
set -euo pipefail
cd "$(dirname "$0")/.."

out="${1:-./backups}"
stamp="$(date +%Y%m%d-%H%M%S)"
mkdir -p "$out"

docker compose exec -T db pg_dump -U keiri -d keiri --format=custom > "$out/keiri-$stamp.dump"
docker compose exec -T backend tar -C /data -czf - receipts > "$out/receipts-$stamp.tar.gz"

echo "バックアップしました: $out/keiri-$stamp.dump, $out/receipts-$stamp.tar.gz"
echo "復元: docker compose exec -T db pg_restore -U keiri -d keiri --clean < $out/keiri-$stamp.dump"
echo "      docker compose exec -T backend tar -C /data -xzf - < $out/receipts-$stamp.tar.gz"
