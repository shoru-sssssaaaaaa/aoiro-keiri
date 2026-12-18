#!/usr/bin/env bash
# VM の初期設定。通常は GitHub Actions の Deploy が ci-deploy.sh 経由で自動で実行する（初回と、この版が上がったとき）。
# 手で実行する場合（VM の中で）:
#   sudo git clone https://github.com/shoru-sssssaaaaaa/aoiro-keiri.git /opt/aoiro-keiri
#   sudo BACKUP_BUCKET=バケット名 APP_USERNAME=ログインID /opt/aoiro-keiri/deploy/gcp/setup-vm.sh
# やること: スワップ、OS の自動更新、Docker、Tailscale（HTTPS で中継）、.env 作成、毎晩のバックアップ、初回起動
# 何度実行しても同じ結果になる（データや .env は消さない）
set -euo pipefail

# 中身を変えたら数字を上げる。上がると次のデプロイで ci-deploy.sh がもう一度実行する
SETUP_VERSION=1

if [[ $EUID -ne 0 ]]; then echo "sudo で実行してください" >&2; exit 1; fi
APP_USERNAME="${APP_USERNAME:-shota}"
KEIRI_HOME=/srv/keiri
HERE="$(cd "$(dirname "$0")" && pwd)"
if [[ ! -f "$KEIRI_HOME/.env" ]]; then
  : "${BACKUP_BUCKET:?BACKUP_BUCKET=（create-infra.sh で作ったバケット名）を指定してください}"
fi

echo "== タイムゾーンを日本時間に（cron とバックアップのファイル名のため）"
timedatectl set-timezone Asia/Tokyo

echo "== スワップ 2GB（メモリ1GB の VM で Java と PostgreSQL を動かすため）"
if [[ ! -f /swapfile ]]; then
  fallocate -l 2G /swapfile
  chmod 600 /swapfile
  mkswap /swapfile
  swapon /swapfile
  echo '/swapfile none swap sw 0 0' >> /etc/fstab
  echo 'vm.swappiness=10' > /etc/sysctl.d/99-keiri-swap.conf
  sysctl -p /etc/sysctl.d/99-keiri-swap.conf
fi

echo "== OS のセキュリティ更新を自動で入れる"
apt-get update
DEBIAN_FRONTEND=noninteractive apt-get install -y ca-certificates curl gnupg git unattended-upgrades
dpkg-reconfigure -f noninteractive unattended-upgrades

echo "== Docker"
if ! command -v docker > /dev/null; then
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/debian/gpg -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/debian $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update
  DEBIAN_FRONTEND=noninteractive apt-get install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin
fi
systemctl enable --now docker

echo "== データの置き場所とアプリの設定（$KEIRI_HOME）"
mkdir -p "$KEIRI_HOME/data/postgres" "$KEIRI_HOME/data/receipts" "$KEIRI_HOME/backups"
chmod 700 "$KEIRI_HOME"
if [[ ! -f "$KEIRI_HOME/.env" ]]; then
  app_password="$(openssl rand -base64 18 | tr -d '/+=' | cut -c1-20)"
  sed -e "s|^APP_USERNAME=.*|APP_USERNAME=$APP_USERNAME|" \
      -e "s|^APP_PASSWORD=.*|APP_PASSWORD=$app_password|" \
      -e "s|^DB_PASSWORD=.*|DB_PASSWORD=$(openssl rand -hex 24)|" \
      -e "s|^BACKUP_BUCKET=.*|BACKUP_BUCKET=$BACKUP_BUCKET|" \
      "$HERE/env.example" > "$KEIRI_HOME/.env"
  chmod 600 "$KEIRI_HOME/.env"
  echo
  echo "  最初のシステム管理者: ID=$APP_USERNAME  パスワード=$app_password"
  echo "  （ログイン後、画面の「アカウント」で自分のパスワードに変えてください）"
  echo
fi

echo "== 毎晩 3:00 のバックアップ"
cat > /etc/cron.d/keiri-backup <<CRON
SHELL=/bin/bash
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
0 3 * * * root $HERE/backup-to-gcs.sh >> /var/log/keiri-backup.log 2>&1
CRON
cat > /etc/logrotate.d/keiri-backup <<'ROT'
/var/log/keiri-backup.log {
    monthly
    rotate 12
    compress
    missingok
    notifempty
}
ROT
systemctl restart cron

echo "== Tailscale"
if ! command -v tailscale > /dev/null; then
  curl -fsSL https://tailscale.com/install.sh | sh
fi
if tailscale status > /dev/null 2>&1; then
  echo "Tailscale には登録済みです"
elif [[ -n "${TS_AUTHKEY_FILE:-}" ]]; then
  # GitHub のシークレット TAILSCALE_AUTHKEY で登録する（ci-deploy.sh から。キーはファイル経由で渡し、コマンドラインに出さない）
  tailscale up --hostname=keiri --auth-key="file:$TS_AUTHKEY_FILE"
elif [[ -t 0 ]]; then
  echo "表示される URL を開いて、自分の Tailscale アカウントでこの VM を登録してください"
  tailscale up --hostname=keiri
else
  echo "Tailscale に登録されていません。GitHub のシークレット TAILSCALE_AUTHKEY を設定してください" >&2
  exit 1
fi
# tailnet の中だけに HTTPS で公開する（インターネットには出ない。Funnel は使わない）
tailscale serve --bg --https=443 http://127.0.0.1:8000

echo "$SETUP_VERSION" > "$KEIRI_HOME/.setup-version"

if [[ -n "${NO_DEPLOY:-}" ]]; then
  exit 0
fi
echo "== アプリの初回起動"
"$HERE/deploy.sh"

cat <<MSG

完了しました。Tailscale を入れた PC・スマホのブラウザで次の URL を開いてください:
  $(tailscale serve status 2>/dev/null | grep -o 'https://[^ ]*' | head -1)
MSG
