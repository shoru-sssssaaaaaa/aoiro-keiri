#!/usr/bin/env bash
# GitHub Actions から VM にデプロイできるようにする（最初に1回。create-infra.sh の最後で自動で実行される）。
# 鍵ファイル（サービスアカウントキー）は作らない。GitHub が発行する一時的な ID トークンを Google が確かめる
# 「Workload Identity 連携」を使うので、GitHub に置くのはプロジェクト番号などの「秘密ではない値」だけになる。
# 単独で実行する場合（Cloud Shell で）:
#   PROJECT_ID=my-project BUCKET=作ったバケット名 deploy/gcp/setup-github-deploy.sh
#
# 作るもの:
#   - デプロイ用サービスアカウント keiri-deployer（できるのは IAP 経由で VM に SSH して sudo することだけ）
#   - Workload Identity プール github と プロバイダ github
#     （このリポジトリの main ブランチで動く GitHub Actions だけを受け付ける）
# 何度実行しても大丈夫（あるものは作り直さない）
set -euo pipefail

: "${PROJECT_ID:?PROJECT_ID=（GCP のプロジェクトID）を指定してください}"
GITHUB_REPO="${GITHUB_REPO:-shoru-sssssaaaaaa/aoiro-keiri}"
REGION="${REGION:-us-west1}"
ZONE="${ZONE:-${REGION}-b}"
VM="${VM:-keiri}"
VM_SA="keiri-vm@${PROJECT_ID}.iam.gserviceaccount.com"
DEPLOYER_NAME="keiri-deployer"
DEPLOYER="${DEPLOYER_NAME}@${PROJECT_ID}.iam.gserviceaccount.com"
POOL="github"
PROVIDER="github"

# 作ったばかりのサービスアカウントは数十秒ほど権限の付与に使えないことがあるので、少し待ってやり直す
retry() {
  local i
  for i in 1 2 3 4 5 6; do
    if "$@" > /dev/null; then return 0; fi
    echo "  …少し待ってやり直します（$i/6）" >&2
    sleep 10
  done
  "$@" > /dev/null
}

BUCKET="${BUCKET:-}"
BUCKET="${BUCKET#gs://}"
BUCKET="${BUCKET%/}"

gcloud config set project "$PROJECT_ID" > /dev/null
PROJECT_NUMBER="$(gcloud projects describe "$PROJECT_ID" --format='value(projectNumber)')"
gcloud services enable iamcredentials.googleapis.com sts.googleapis.com oslogin.googleapis.com \
  iap.googleapis.com compute.googleapis.com

echo "== デプロイ用サービスアカウント"
if ! gcloud iam service-accounts describe "$DEPLOYER" > /dev/null 2>&1; then
  gcloud iam service-accounts create "$DEPLOYER_NAME" --display-name="keiri GitHub Actions deployer"
fi
# VM を探す（viewer）、IAP のトンネルを通る
for role in roles/compute.viewer roles/iap.tunnelResourceAccessor; do
  retry gcloud projects add-iam-policy-binding "$PROJECT_ID" \
    --member="serviceAccount:$DEPLOYER" --role="$role" --condition=None
done
# OS Login で sudo できるユーザーとして入れるのは、この VM だけ（プロジェクトのほかの VM には入れない）
retry gcloud compute instances add-iam-policy-binding "$VM" --zone="$ZONE" \
  --member="serviceAccount:$DEPLOYER" --role=roles/compute.osAdminLogin
# サービスアカウント付きの VM に OS Login で入るのに必要
retry gcloud iam service-accounts add-iam-policy-binding "$VM_SA" \
  --member="serviceAccount:$DEPLOYER" --role=roles/iam.serviceAccountUser

echo "== Workload Identity 連携（GitHub Actions → Google Cloud）"
if ! gcloud iam workload-identity-pools describe "$POOL" --location=global > /dev/null 2>&1; then
  gcloud iam workload-identity-pools create "$POOL" --location=global --display-name="GitHub Actions"
fi
condition="assertion.repository=='${GITHUB_REPO}' && assertion.ref=='refs/heads/main'"
mapping="google.subject=assertion.sub,attribute.repository=assertion.repository,attribute.ref=assertion.ref"
if ! gcloud iam workload-identity-pools providers describe "$PROVIDER" \
      --location=global --workload-identity-pool="$POOL" > /dev/null 2>&1; then
  gcloud iam workload-identity-pools providers create-oidc "$PROVIDER" \
    --location=global --workload-identity-pool="$POOL" --display-name="GitHub" \
    --issuer-uri="https://token.actions.githubusercontent.com" \
    --attribute-mapping="$mapping" --attribute-condition="$condition"
else
  gcloud iam workload-identity-pools providers update-oidc "$PROVIDER" \
    --location=global --workload-identity-pool="$POOL" \
    --attribute-mapping="$mapping" --attribute-condition="$condition" > /dev/null
fi
retry gcloud iam service-accounts add-iam-policy-binding "$DEPLOYER" \
  --role=roles/iam.workloadIdentityUser \
  --member="principalSet://iam.googleapis.com/projects/${PROJECT_NUMBER}/locations/global/workloadIdentityPools/${POOL}/attribute.repository/${GITHUB_REPO}"

cat <<MSG

==========================================================================
GitHub のリポジトリ（https://github.com/${GITHUB_REPO}）の
Settings → Secrets and variables → Actions →「Variables」タブに、次の値を登録してください:

  GCP_PROJECT_ID                  ${PROJECT_ID}
  GCP_ZONE                        ${ZONE}
  GCP_VM_NAME                     ${VM}
  GCP_WORKLOAD_IDENTITY_PROVIDER  projects/${PROJECT_NUMBER}/locations/global/workloadIdentityPools/${POOL}/providers/${PROVIDER}
  GCP_SERVICE_ACCOUNT             ${DEPLOYER}
  BACKUP_BUCKET                   ${BUCKET:-（create-infra.sh で作ったバケット名）}
  APP_USERNAME                    （最初のシステム管理者のログインID。例: shota）

「Secrets」タブには APP_PASSWORD・TAILSCALE_AUTHKEY・ANTHROPIC_API_KEY を登録します。
詳しくは docs/deploy-gcp.md を見てください。
==========================================================================
MSG
