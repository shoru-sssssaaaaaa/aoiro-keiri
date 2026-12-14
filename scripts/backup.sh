#!/usr/bin/env bash
# 帳簿（PostgreSQL）と証憑ファイルをバックアップする。
# 青色申告の帳簿・書類は原則7年間の保存が必要です。出力先は別のディスクやクラウドに置いてください。
#   使い方: scripts/backup.sh [出力先ディレクトリ]（既定: ./backups。相対パスは実行した場所から）
set -euo pipefail

out="${1:-./backups}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"   # リポジトリへ移動する前に絶対パスにする
cd "$(dirname "$0")/.."

stamp="$(date +%Y%m%d-%H%M%S)"
db_file="$out/keiri-$stamp.dump"
receipts_file="$out/receipts-$stamp.tar.gz"

# 失敗したときに途中までのファイルを残さない（完全なバックアップに見えてしまうため）
cleanup() { rm -f "$db_file.partial" "$receipts_file.partial"; }
trap cleanup ERR

docker compose exec -T db pg_dump -U keiri -d keiri --format=custom > "$db_file.partial"
docker compose exec -T backend tar -C /data -czf - receipts > "$receipts_file.partial"
mv "$db_file.partial" "$db_file"
mv "$receipts_file.partial" "$receipts_file"

echo "バックアップしました: $db_file, $receipts_file"
echo "復元: docker compose exec -T db pg_restore -U keiri -d keiri --clean --if-exists < $db_file"
echo "      docker compose exec -T backend tar -C /data -xzf - < $receipts_file"
