#!/usr/bin/env bash
# GitHub Actions（.github/workflows/deploy.yml）から SSH で呼ばれる入口。VM の中で root で動く。
# 設定と秘密の値は、コマンドラインやログに出ないよう標準入力で受け取る（1行に KEY=値）。
#   受け取るもの: APP_USERNAME APP_PASSWORD BACKUP_BUCKET ANTHROPIC_API_KEY AI_MODEL IMAGE_PREFIX IMAGE_TAG
#                 TAILSCALE_AUTHKEY（初回の Tailscale 登録だけに使う。.env には書かない）
#                 GHCR_TOKEN（イメージ取得のためだけに使う。この実行が終わったら消す）
# やること:
#   1. /srv/keiri/.env を GitHub の値で更新する（DB_PASSWORD は VM で作ったものをずっと使う）
#   2. まだなら VM の初期設定（setup-vm.sh）
#   3. deploy.sh（デプロイ直前のバックアップ → コンテナの入れ替え）
set -euo pipefail
if [[ $EUID -ne 0 ]]; then echo "sudo で実行してください" >&2; exit 1; fi
HERE="$(cd "$(dirname "$0")" && pwd)"
KEIRI_HOME=/srv/keiri
ENV_FILE="$KEIRI_HOME/.env"

declare -A in=()
while IFS= read -r line || [[ -n "$line" ]]; do
  [[ -z "$line" ]] && continue
  key="${line%%=*}"
  [[ "$key" =~ ^[A-Z_][A-Z0-9_]*$ ]] || { echo "設定の形式が正しくありません（KEY=値）" >&2; exit 1; }
  in[$key]="${line#*=}"
done

: "${in[BACKUP_BUCKET]:?GitHub の変数 BACKUP_BUCKET が空です}"
# gs:// や末尾の / が付いていても受け付ける
in[BACKUP_BUCKET]="${in[BACKUP_BUCKET]#gs://}"
in[BACKUP_BUCKET]="${in[BACKUP_BUCKET]%/}"
: "${in[IMAGE_TAG]:?IMAGE_TAG が空です}"

for key in "${!in[@]}"; do
  if [[ "${in[$key]}" == *"'"* ]]; then
    echo "$key に ' （シングルクォート）は使えません。値を変えてください" >&2
    exit 1
  fi
done

mkdir -p "$KEIRI_HOME"
chmod 700 "$KEIRI_HOME"

# 1. .env を作り直す。DB_PASSWORD は最初に1回だけ作り、以後は変えない（変えると DB に接続できなくなる）
db_password=""
if [[ -f "$ENV_FILE" ]]; then
  db_password="$(sed -n "s/^DB_PASSWORD=//p" "$ENV_FILE" | tail -1 | tr -d "'\"")"
fi
has_data=false
if [[ -n "$(ls -A "$KEIRI_HOME/data/postgres" 2>/dev/null)" ]]; then has_data=true; fi
if [[ -z "$db_password" ]]; then
  if [[ "$has_data" == true ]]; then
    echo "DB のデータがあるのに $ENV_FILE に DB_PASSWORD がありません。手で直してください" >&2
    exit 1
  fi
  db_password="$(openssl rand -hex 24)"
fi
# 初回の起動（DB がまだ空）では、最初のシステム管理者を作るためにパスワードが要る
if [[ "$has_data" == false ]]; then
  pw="${in[APP_PASSWORD]:-}"
  if [[ -z "$pw" ]]; then
    echo "初回の起動には GitHub のシークレット APP_PASSWORD（10文字以上）が必要ですが、空でした" >&2
    exit 1
  elif (( ${#pw} < 10 )); then
    echo "GitHub のシークレット APP_PASSWORD が短すぎます（${#pw}文字）。10文字以上にしてください" >&2
    exit 1
  fi
  user="${in[APP_USERNAME]:-}"
  if (( ${#user} < 3 )); then
    echo "初回の起動には GitHub の変数 APP_USERNAME（3文字以上。Secrets ではなく Variables タブ）が必要です（今は${#user}文字）" >&2
    exit 1
  fi
fi

tmp="$(mktemp "$KEIRI_HOME/.env.XXXXXX")"
trap 'rm -f "$tmp"' EXIT
chmod 600 "$tmp"
{
  echo "# GitHub Actions（Deploy）が書き出したファイルです。手で直しても次のデプロイで上書きされます"
  echo "# 値を変えるときは GitHub のリポジトリの Settings → Secrets and variables → Actions で変えてください"
  echo "DB_PASSWORD='$db_password'"
  echo "DATA_DIR='$KEIRI_HOME/data'"
  for key in APP_USERNAME APP_PASSWORD BACKUP_BUCKET ANTHROPIC_API_KEY AI_MODEL IMAGE_PREFIX IMAGE_TAG; do
    echo "$key='${in[$key]:-}'"
  done
} > "$tmp"
mv "$tmp" "$ENV_FILE"
trap - EXIT

# 2. VM の初期設定（済んでいれば飛ばす）
SETUP_VERSION="$(sed -n 's/^SETUP_VERSION=//p' "$HERE/setup-vm.sh")"
if [[ "$(cat "$KEIRI_HOME/.setup-version" 2>/dev/null || true)" != "$SETUP_VERSION" ]]; then
  ts_key_file=""
  if [[ -n "${in[TAILSCALE_AUTHKEY]:-}" ]]; then
    ts_key_file="$(mktemp)"
    printf '%s' "${in[TAILSCALE_AUTHKEY]}" > "$ts_key_file"
  fi
  # setup-vm.sh が失敗してもキーのファイルを残さない
  trap 'rm -f "$ts_key_file"' EXIT
  TS_AUTHKEY_FILE="$ts_key_file" NO_DEPLOY=1 "$HERE/setup-vm.sh"
  rm -f "$ts_key_file"
  trap - EXIT
fi

# 3. デプロイ。ghcr.io へのログインはこの実行の間だけ
logout() { docker logout ghcr.io > /dev/null 2>&1 || true; }
trap logout EXIT
if [[ -n "${in[GHCR_TOKEN]:-}" ]]; then
  printf '%s' "${in[GHCR_TOKEN]}" | docker login ghcr.io -u github-actions --password-stdin > /dev/null
fi
"$HERE/deploy.sh"

if command -v tailscale > /dev/null; then
  url="$(tailscale serve status 2>/dev/null | grep -o 'https://[^ ]*' | head -1 || true)"
  if [[ -n "$url" ]]; then echo "アプリの URL（Tailscale を入れた端末から）: $url"; fi
fi
exit 0
