#!/usr/bin/env bash
# Google Cloud に経理アプリ用の VM・ネットワーク・バックアップ用バケットを作る（最初に1回だけ）。
# Cloud Shell（コンソール右上の「>_」）で実行します:
#   git clone https://github.com/shoru-sssssaaaaaa/aoiro-keiri.git && cd aoiro-keiri
#   PROJECT_ID=my-project BUCKET=my-keiri-backup-xxxx deploy/gcp/create-infra.sh
#
# 作るもの（すべて無料枠か、それに近い料金）:
#   - 専用 VPC（外からの接続は Google の IAP 経由の SSH だけ許可。アプリのポートは開けない）
#   - VM: e2-micro / 標準永続ディスク 30GB / Debian 12（無料枠の米国リージョン）
#   - 週1回のディスクのスナップショット（4週間保持）
#   - バックアップ用 Cloud Storage バケット（VM と別リージョン。VM からは追加と読み取りのみ、削除・上書き不可）
set -euo pipefail

: "${PROJECT_ID:?PROJECT_ID=（GCP のプロジェクトID）を指定してください}"
: "${BUCKET:?BUCKET=（世界で一意なバケット名。例: keiri-backup-ランダム文字列）を指定してください}"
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

echo "== ネットワーク（default VPC は SSH などを全世界に開けているので使わない）"
gcloud compute networks create "$NETWORK" --subnet-mode=custom
gcloud compute networks subnets create keiri-subnet \
  --network="$NETWORK" --region="$REGION" --range=10.10.0.0/24
# IAP（Google のログインを通した踏み台）からの SSH だけ許可。これ以外の受信はすべて拒否される
gcloud compute firewall-rules create keiri-allow-iap-ssh \
  --network="$NETWORK" --direction=INGRESS --action=allow --rules=tcp:22 \
  --source-ranges=35.235.240.0/20

echo "== VM 用のサービスアカウント（権限はバックアップ用バケットへの追加・読み取りだけ）"
gcloud iam service-accounts create "$SA_NAME" --display-name="keiri VM"

echo "== バックアップ用バケット"
gcloud storage buckets create "gs://$BUCKET" \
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
gcloud storage buckets add-iam-policy-binding "gs://$BUCKET" \
  --member="serviceAccount:$SA" --role=roles/storage.objectCreator
gcloud storage buckets add-iam-policy-binding "gs://$BUCKET" \
  --member="serviceAccount:$SA" --role=roles/storage.objectViewer

echo "== スナップショットのスケジュール（毎週日曜 18:00 UTC = 月曜 3:00 JST、4週間保持）"
gcloud compute resource-policies create snapshot-schedule keiri-weekly \
  --region="$REGION" --weekly-schedule=sunday --start-time=18:00 \
  --max-retention-days=28 --on-source-disk-delete=keep-auto-snapshots

echo "== VM"
# 外部 IP は Tailscale と OS 更新の外向き通信のため（受信はファイアウォールで閉じている）
gcloud compute instances create "$VM" \
  --zone="$ZONE" --machine-type=e2-micro \
  --subnet=keiri-subnet \
  --image-family=debian-12 --image-project=debian-cloud \
  --boot-disk-type=pd-standard --boot-disk-size=30GB \
  --no-boot-disk-auto-delete \
  --service-account="$SA" --scopes=cloud-platform \
  --shielded-secure-boot --shielded-vtpm --shielded-integrity-monitoring \
  --metadata=enable-oslogin=TRUE \
  --deletion-protection
gcloud compute disks add-resource-policies "$VM" \
  --zone="$ZONE" --resource-policies=keiri-weekly

cat <<MSG

できました。次は VM に入って初期設定をします:
  gcloud compute ssh $VM --zone=$ZONE --tunnel-through-iap
  （VM の中で）
  sudo git clone https://github.com/shoru-sssssaaaaaa/aoiro-keiri.git /opt/aoiro-keiri
  sudo BACKUP_BUCKET=$BUCKET /opt/aoiro-keiri/deploy/gcp/setup-vm.sh
MSG
