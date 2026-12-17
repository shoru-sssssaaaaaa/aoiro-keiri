# shellcheck shell=bash
# deploy.sh / backup-to-gcs.sh から読み込む共通設定
KEIRI_HOME="${KEIRI_HOME:-/srv/keiri}"
KEIRI_REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_FILE="$KEIRI_HOME/.env"

if [[ ! -f "$ENV_FILE" ]]; then
  echo "$ENV_FILE がありません。先に setup-vm.sh を実行してください" >&2
  exit 1
fi
set -a
# shellcheck disable=SC1090
source "$ENV_FILE"
set +a
DATA_DIR="${DATA_DIR:-$KEIRI_HOME/data}"

dc() {
  docker compose --env-file "$ENV_FILE" -f "$KEIRI_REPO/deploy/gcp/compose.yml" "$@"
}

db_running() {
  [[ -n "$(dc ps --status running -q db 2>/dev/null)" ]]
}
