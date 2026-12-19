#!/usr/bin/env bash
# Google Cloud に経理アプリ用の VM・ネットワーク・バックアップ用バケットを作る（最初に1回だけ）。
# Cloud Shell（コンソール右上の「>_」）で実行します:
#   git clone https://github.com/shoru-sssssaaaaaa/aoiro-keiri.git && cd aoiro-keiri
#   PROJECT_ID=my-project deploy/gcp/create-infra.sh
# 途中で止まっても、同じコマンドをもう一度実行すれば続きから作る（あるものは作り直さない）。
# バケット名は省略すると、このプロジェクトの keiri-backup-… を使う（なければランダムな名前で作る）
#
# 作るもの（すべて無料枠か、それに近い料金）:
#   - 専用 VPC（外からの接続は Google の IAP 経由の SSH だけ許可。アプリのポートは開けない）
#   - VM: e2-micro / 標準永続ディスク 30GB / Debian 12（無料枠の米国リージョン）
#   - 週1回のディスクのスナップショット（4週間保持）
#   - バックアップ用 Cloud Storage バケット（VM と別リージョン。VM からは追加と読み取りのみ、削除・上書き不可）
#   - GitHub Actions からデプロイするための設定（setup-github-deploy.sh。鍵ファイルは作らない）
# 最後に、GitHub に登録する値が表示されます
set -euo pipefail

: "${PROJECT_ID:?PROJECT_ID=（GCP のプロジェクトID）を指定してください}"
REGION="${REGION:-us-west1}"            # 無料枠: us-west1 / us-central1 / us-east1
ZONE="${ZONE:-${REGION}-b}"
BUCKET_LOCATION="${BUCKET_LOCATION:-us-central1}"   # VM と別の無料枠リージョンにする
VM="${VM:-keiri}"
NETWORK="keiri-net"
SA_NAME="keiri-vm"
SA="${SA_NAME}@${PROJECT_ID}.iam.gserviceaccount.com"

if [[ "$REGION" == "$BUCKET_LOCATION" ]]; then
  echo "BUCKET_LOCATION は VM のリージョン（$REGION）と別にしてください" >&2
  exit 1
fi

gcloud config set project "$PROJECT_ID"
gcloud services enable compute.googleapis.com storage.googleapis.com iap.googleapis.com

# すでにあれば作らない（2回目以降の実行・途中で止まったあとの再実行のため）
exists() { "$@" > /dev/null 2>&1; }
# 作ったばかりのサービスアカウントは数十秒ほど権限の付与に使えないことがあるので、少し待ってやり直す
retry() {
  local i
  for i in 1 2 3 4 5 6; do
    if "$@"; then return 0; fi
    echo "  …少し待ってやり直します（$i/6）" >&2
    sleep 10
  done
  "$@"
}

# バケット名（gs:// や末尾の / が付いていても受け付ける）
BUCKET="${BUCKET:-}"
BUCKET="${BUCKET#gs://}"
BUCKET="${BUCKET%/}"
if [[ -z "$BUCKET" ]]; then
  # 一覧が取れなかったときに「まだない」と思って2つ目を作らないよう、失敗したら止める
  if ! all_buckets="$(gcloud storage buckets list --format='value(name)')"; then
    echo "バケットの一覧を取れませんでした。少し待ってから、もう一度実行してください" >&2
    exit 1
  fi
  found="$(grep '^keiri-backup-' <<< "$all_buckets" || true)"
  if [[ "$(grep -c . <<< "$found")" -gt 1 ]]; then
    echo "keiri-backup- で始まるバケットが複数あります。使うものを BUCKET=名前 で指定してください:" >&2
    echo "$found" >&2
    exit 1
  fi
  BUCKET="${found:-keiri-backup-$(openssl rand -hex 4)}"
fi
echo "バックアップ用バケット: $BUCKET"

echo "== ネットワーク（default VPC は SSH などを全世界に開けているので使わない）"
exists gcloud compute networks describe "$NETWORK" \
  || gcloud compute networks create "$NETWORK" --subnet-mode=custom
exists gcloud compute networks subnets describe keiri-subnet --region="$REGION" \
  || gcloud compute networks subnets create keiri-subnet \
       --network="$NETWORK" --region="$REGION" --range=10.10.0.0/24
# IAP（Google のログインを通した踏み台）からの SSH だけ許可。これ以外の受信はすべて拒否される
exists gcloud compute firewall-rules describe keiri-allow-iap-ssh \
  || gcloud compute firewall-rules create keiri-allow-iap-ssh \
       --network="$NETWORK" --direction=INGRESS --action=allow --rules=tcp:22 \
       --source-ranges=35.235.240.0/20

echo "== VM 用のサービスアカウント（権限はバックアップ用バケットへの追加・読み取りだけ）"
exists gcloud iam service-accounts describe "$SA" \
  || gcloud iam service-accounts create "$SA_NAME" --display-name="keiri VM"

echo "== バックアップ用バケット"
exists gcloud storage buckets describe "gs://$BUCKET" \
  || gcloud storage buckets create "gs://$BUCKET" \
       --location="$BUCKET_LOCATION" --default-storage-class=STANDARD \
       --uniform-bucket-level-access --public-access-prevention \
       --soft-delete-duration=30d
lifecycle="$(mktemp)"
cat > "$lifecycle" <<'JSON'
{
  "rule": [
    {"action": {"type": "Delete"}, "condition": {"age": 60, "matchesPrefix": ["db/daily/"]}},
    {"action": {"type": "Delete"}, "condition": {"age": 3000, "matchesPrefix": ["db/monthly/"]}}
  ]
}
JSON
gcloud storage buckets update "gs://$BUCKET" --lifecycle-file="$lifecycle"
rm -f "$lifecycle"
# objectCreator は追加だけ（削除・上書きはできない）。objectViewer は同期と復元のための読み取り
retry gcloud storage buckets add-iam-policy-binding "gs://$BUCKET" \
  --member="serviceAccount:$SA" --role=roles/storage.objectCreator > /dev/null
retry gcloud storage buckets add-iam-policy-binding "gs://$BUCKET" \
  --member="serviceAccount:$SA" --role=roles/storage.objectViewer > /dev/null

echo "== スナップショットのスケジュール（毎週日曜 18:00 UTC = 月曜 3:00 JST、4週間保持）"
exists gcloud compute resource-policies describe keiri-weekly --region="$REGION" \
  || gcloud compute resource-policies create snapshot-schedule keiri-weekly \
       --region="$REGION" --weekly-schedule=sunday --start-time=18:00 \
       --max-retention-days=28 --on-source-disk-delete=keep-auto-snapshots

echo "== VM"
# 外部 IP は Tailscale と OS 更新の外向き通信のため（受信はファイアウォールで閉じている）
exists gcloud compute instances describe "$VM" --zone="$ZONE" \
  || retry gcloud compute instances create "$VM" \
       --zone="$ZONE" --machine-type=e2-micro \
       --subnet=keiri-subnet \
       --image-family=debian-12 --image-project=debian-cloud \
       --boot-disk-type=pd-standard --boot-disk-size=30GB \
       --no-boot-disk-auto-delete \
       --service-account="$SA" --scopes=cloud-platform \
       --shielded-secure-boot --shielded-vtpm --shielded-integrity-monitoring \
       --metadata=enable-oslogin=TRUE \
       --deletion-protection
disk_policies="$(gcloud compute disks describe "$VM" --zone="$ZONE" --format='value(resourcePolicies)')"
if [[ "$disk_policies" != *keiri-weekly* ]]; then
  gcloud compute disks add-resource-policies "$VM" \
    --zone="$ZONE" --resource-policies=keiri-weekly
fi

echo "== GitHub Actions からのデプロイ"
PROJECT_ID="$PROJECT_ID" BUCKET="$BUCKET" REGION="$REGION" ZONE="$ZONE" VM="$VM" \
  "$(dirname "$0")/setup-github-deploy.sh"
