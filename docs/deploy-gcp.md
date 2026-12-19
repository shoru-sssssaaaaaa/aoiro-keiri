# Google Cloud へのデプロイ（VM 1台 + Tailscale）

自分の会社用（ユーザー数人・会社1社）に、なるべく安く・安全に動かすための構成です。

## 構成と月額の目安

```
 あなたの PC・スマホ（Tailscale アプリ）
        │  Tailscale の暗号化通信（インターネットには公開しない）
        ▼
 ┌─ Google Cloud（us-west1）──────────────────────────┐
 │ VM: e2-micro（無料枠） 標準ディスク 30GB（無料枠）     │
 │   tailscale serve (HTTPS) → 127.0.0.1:8000          │
 │   docker compose: frontend(nginx) / backend / db     │
 │   /srv/keiri/data … 帳簿 DB と証憑（永続ディスク）     │
 │ ファイアウォール: 受信は IAP 経由の SSH だけ           │
 │ 週1回ディスクのスナップショット（4週間保持）           │
 └─────────────────────────────────────────────────────┘
        │ 毎晩 3:00 とデプロイ直前にバックアップ（追加のみ・削除不可）
        ▼
 Cloud Storage（us-central1 = 別リージョン）
   db/daily/ 60日分、db/monthly/ 約8年分、receipts/ 全証憑
```

| 項目 | 月額 |
| --- | --- |
| VM（e2-micro）・標準ディスク 30GB | 0円（無料枠） |
| 外部 IPv4 アドレス（Tailscale と OS 更新の外向き通信に必要） | 約3.65ドル |
| スナップショット（使っている分だけ。数GB） | 数十円 |
| Cloud Storage（5GB まで） | 0円（無料枠） |
| Tailscale（Personal プラン、6人まで） | 0円 |
| **合計** | **約4ドル（約600円）** |

無料枠は1つの請求先アカウントにつき e2-micro 1台分です。ほかに VM を動かしている場合は料金がかかります。

### 安全のしくみ

- アプリのポートはインターネットに開けていません。Tailscale に登録した端末からしか見えません。
- そのうえでアプリのログイン（ID・パスワード、10回失敗で15分ロック）が必要です。この構成ではアプリから見た接続元がすべて同じになるため、ロックは端末ごとではなくログインIDごとにかかります（tailnet の端末は自分たちのものだけなので実害は小さいですが、ロックされたら15分待ってください）。
- 通信は Tailscale の HTTPS（`https://keiri.xxxx.ts.net`）なので、Cookie は HTTPS だけで送ります。
- VM への SSH は Google アカウントでログインした IAP 経由だけです（パスワードや公開の SSH ポートはありません）。
- OS のセキュリティ更新は自動で入ります。
- VM はバックアップ用バケットにファイルを**追加・読み取りしかできません**。VM が乗っ取られても過去のバックアップは消せません（削除されたファイルも30日間は復元できます）。

## しくみ（main にマージすると自動でデプロイ）

```
 PR を main にマージ
   → GitHub Actions「Images」: イメージを作って ghcr.io に置く
   → GitHub Actions「Deploy」: Google Cloud にログイン（鍵ファイルなし）→ IAP 経由で VM に SSH
        → VM の .env を GitHub の値で書き出す → 初回だけ VM の初期設定
        → デプロイ直前のバックアップ → コンテナの入れ替え
```

あなたが用意する値は、すべて GitHub の **Settings → Secrets and variables → Actions** に登録します。VM に入って設定ファイルを手で書く必要はありません。

- Google Cloud へのログインは「Workload Identity 連携」を使います。サービスアカウントの鍵ファイル（JSON）は作らず、GitHub に置くのは**秘密ではない値**（プロジェクト番号など）だけです。鍵ファイルは漏れると誰でも使えてしまうため、Google も非推奨にしています。
- このリポジトリの **main ブランチで動くワークフローだけ**が Google Cloud にログインできます（PR やフォークからは不可）。
- デプロイ用のアカウント（`keiri-deployer`）にできるのは、IAP 経由で VM に SSH することだけです。
- 秘密の値（パスワードや API キー）は SSH の標準入力で VM に渡すので、コマンドラインやログには出ません。

## 1. 事前準備（ブラウザで）

1. **Google Cloud**: プロジェクトを作り、請求先アカウントをつなぎます。プロジェクトIDを控えてください。
2. **予算アラート**: 「お支払い」→「予算とアラート」で、月1,000円などの予算を作り、メール通知をオンにします（想定外の課金にすぐ気づけます）。
3. **Tailscale**: https://tailscale.com で無料アカウントを作り、使う PC・スマホに Tailscale アプリを入れてログインします。
   - 管理画面の **DNS** で **MagicDNS** と **HTTPS Certificates** をオンにします。
   - 管理画面の **Settings → Keys →「Generate auth key」** で、VM を登録するための認証キー（`tskey-auth-...`）を作ります。Reusable はオフ、有効期限は既定（90日）のままで構いません（初回のデプロイで1回使うだけです）。
   - もう1人のユーザーは「Users」→「Invite users」で招待し、その人の端末にも Tailscale を入れてもらいます。
4. **Anthropic の API キー（任意）**: レシートの AI 読み取りを使うなら、https://console.anthropic.com の「API Keys」で作ります。使わないなら不要です。

## 2. Google Cloud にリソースを作る（Cloud Shell で1回）

コンソール右上の「Cloud Shell をアクティブにする（>_）」を開いて実行します。バックアップ用バケットの名前（`keiri-backup-ランダムな文字`）は自動で決まります。

```sh
git clone https://github.com/shoru-sssssaaaaaa/aoiro-keiri.git && cd aoiro-keiri
PROJECT_ID=あなたのプロジェクトID deploy/gcp/create-infra.sh
```

途中でエラーになったり Ctrl+C で止めてしまったりしても、同じコマンドをもう一度実行すれば続きから作ります（できているものは作り直しません。バケットもこのプロジェクトの `keiri-backup-…` をそのまま使います）。すでに `aoiro-keiri` フォルダがあるときは、`cd aoiro-keiri && git pull` してから2行目だけを実行します。

VM・ネットワーク・バックアップ用バケットに加えて、GitHub Actions からデプロイするための設定（デプロイ用サービスアカウントと Workload Identity 連携）を作ります。最後に **GitHub に登録する値の一覧**が表示されるので控えてください。リージョンを変えるときは `REGION=us-central1 BUCKET_LOCATION=us-east1` のように指定します（無料枠は us-west1 / us-central1 / us-east1 だけ）。

一覧をもう一度出したいとき（または、以前の版の create-infra.sh で VM を作ってあるとき）は、次を実行します。何度実行しても大丈夫です。

```sh
PROJECT_ID=あなたのプロジェクトID BUCKET=作ったバケット名 deploy/gcp/setup-github-deploy.sh   # バケット名は gcloud storage buckets list --format="value(name)" で確認できます
```

## 3. GitHub に値を登録する（1回）

https://github.com/shoru-sssssaaaaaa/aoiro-keiri/settings/secrets/actions を開きます。

**Variables タブ**（「New repository variable」。秘密ではない値）

| 名前 | 値 | 必須 |
| --- | --- | --- |
| `GCP_PROJECT_ID` | プロジェクトID（手順2の一覧） | 必須。**これを登録するまでデプロイは動きません** |
| `GCP_ZONE` | 例: `us-west1-b`（手順2の一覧） | 必須 |
| `GCP_VM_NAME` | `keiri`（手順2の一覧） | 必須 |
| `GCP_WORKLOAD_IDENTITY_PROVIDER` | `projects/数字/locations/global/workloadIdentityPools/github/providers/github` | 必須 |
| `GCP_SERVICE_ACCOUNT` | `keiri-deployer@プロジェクトID.iam.gserviceaccount.com` | 必須 |
| `BACKUP_BUCKET` | バックアップ用バケット名（`gs://` は付けない） | 必須 |
| `APP_USERNAME` | 最初のシステム管理者のログインID（3文字以上。例: `shota`） | 必須 |
| `AI_MODEL` | AI 読み取りに使うモデル。空なら既定（`claude-opus-5-5`） | 任意 |

**Secrets タブ**（「New repository secret」。登録後は GitHub でも中身を見られません）

| 名前 | 値 | 必須 |
| --- | --- | --- |
| `APP_PASSWORD` | 最初のシステム管理者のパスワード（10文字以上。`'` と改行は使えません） | 初回は必須 |
| `TAILSCALE_AUTHKEY` | 手順1で作った `tskey-auth-...` | 初回は必須 |
| `ANTHROPIC_API_KEY` | `sk-ant-...`。空なら AI 読み取りは無効 | 任意 |

`APP_USERNAME` / `APP_PASSWORD` は**ユーザーが1人もいない最初の起動のときだけ**使われます。ログイン後に画面の「アカウント」でパスワードを変えれば、GitHub の `APP_PASSWORD` は消しても構いません（残しておいても、以後は使われません）。

## 4. 最初のデプロイ

登録が済んだら、GitHub の **Actions →「Deploy」→「Run workflow」**（ブランチは main、SHA は空のまま）を押します。以後は、PR を main にマージするたびに Images → Deploy の順で自動で実行されます（10分ほど）。

最初のデプロイでは VM の初期設定（Docker、Tailscale への登録、毎晩のバックアップ、スワップなど）も自動で行うので、15分ほどかかります。終わったら:

1. Tailscale の管理画面の **Machines** に `keiri` が出ているので、「…」→ **Disable key expiry** を選びます（そのままだと180日ほどで VM が tailnet から外れ、アプリが開けなくなります）。
2. Tailscale を入れた PC・スマホで `https://keiri.xxxx.ts.net`（Deploy の実行ログの最後に表示されます）を開き、`APP_USERNAME` / `APP_PASSWORD` でログインします。
3. 画面の「アカウント」でパスワードを変えます。2人目のユーザーは「システム管理」または「会社とメンバー」で作成します。スマホはホーム画面に追加しておくと便利です。

## 5. 更新・設定の変更・前の版に戻す

- **更新**: PR を main にマージするだけです。CI と同じ main のコミットのイメージが、そのまま VM に入ります。
- **設定の変更**（API キーを入れる・モデルを変えるなど）: GitHub の Secrets / Variables を変えてから、Actions →「Deploy」→「Run workflow」を押します。VM の `/srv/keiri/.env` はデプロイのたびに GitHub の値で書き出されるので、VM で手で直しても上書きされます。
- **前の版に戻す**: Actions →「Deploy」→「Run workflow」で、戻したいコミットの SHA（GitHub のコミット一覧の英数字40桁）を入れて実行します。最新に戻すときは SHA を空にして実行します。
  - 戻せるのは main に入ったコミットで、イメージが作られたもの（Images が成功したもの）だけです。PR のコミットなどは受け付けません。
  - 戻るのはアプリ（イメージ）だけで、VM のスクリプトは main の最新のままです。DB のスキーマは戻らないので、新しい版で DB が変わった後に古い版へ戻すと動かないことがあります。その場合はバックアップからの復元（手順6）と組み合わせます。

**データは消えません。** 理由:

- 帳簿 DB（`/srv/keiri/data/postgres`）と証憑（`/srv/keiri/data/receipts`）は VM の永続ディスク上のフォルダにあり、コンテナを作り直しても残ります。
- デプロイはコンテナを入れ替えるだけで、データを消すコマンド（`docker compose down -v` など）は使いません。VM で手で操作するときも `docker compose` を直接実行せず、`deploy.sh` を使ってください。
- デプロイでは、新しいイメージを取ってきたあと、入れ替える前に必ず Cloud Storage へバックアップします（`db/daily/keiri-日時-predeploy.dump`）。イメージの取得やバックアップに失敗したら、今動いているものには触らずにデプロイを中止します。
- DB のパスワードは最初のデプロイで VM が作り、以後は変えません（GitHub には置きません）。
- DB のスキーマは起動時に Flyway が自動で更新します（データを残したまま列やテーブルを追加します）。

VM に入って手でデプロイし直す（今の `.env` の版を起動し直す）こともできます。イメージは非公開なので、先に ghcr.io にログインします（ユーザー名は GitHub のユーザー名、パスワードは `read:packages` 権限だけの Personal access token (classic)）。通常は「Run workflow」で足ります。

```sh
gcloud compute ssh keiri --zone=us-west1-b --tunnel-through-iap
sudo docker login ghcr.io
sudo /opt/aoiro-keiri/deploy/gcp/deploy.sh
sudo docker logout ghcr.io
```

## 6. バックアップの確認と復元

- 毎晩 3:00（日本時間）に自動で実行されます。結果は VM の `/var/log/keiri-backup.log`、最後に成功した日時は `/srv/keiri/backups/last-success` で確認できます。
- 手動で取る: `sudo /opt/aoiro-keiri/deploy/gcp/backup-to-gcs.sh manual`
- 中身の一覧: `sudo gcloud storage ls gs://バケット名/db/daily/`（コンソールの Cloud Storage からも見られます）
- **復元**: 戻す前に今の状態を `prerestore` としてバックアップしてから置き換えます。

```sh
sudo /opt/aoiro-keiri/deploy/gcp/restore.sh gs://バケット名/db/daily/keiri-20270105-030000.dump
```

- **VM ごと壊れたとき**: コンソールの「Compute Engine」→「スナップショット」から最新のスナップショットでディスクを作って VM を作り直すか、手順2〜3で新しい VM を作ってから `restore.sh` で戻します。
- 年に1回は、バケットから手元の PC にもダンプをダウンロードしておくと安心です（7年保存のため）。

## 7. 困ったとき

- **ログ**: `sudo docker compose --env-file /srv/keiri/.env -f /opt/aoiro-keiri/deploy/gcp/compose.yml logs --tail=100 backend`
- **遅い・落ちる（メモリ不足）**: VM を e2-small（メモリ2GB、月約12ドル）に変えます。コンソールで VM を停止 →「編集」→ マシンタイプを e2-small → 起動。データはそのまま残ります。`deploy/gcp/compose.yml` の `JAVA_OPTS` の `-Xmx` と `mem_limit` を増やすとさらに余裕が出ます。
- **スマホから開けない**: スマホの Tailscale アプリが接続中（Active）か確認します。
- **Deploy が「Skipped」になる**: Variables の `GCP_PROJECT_ID` が未登録です。
- **Deploy が Google Cloud へのログインで失敗する**: `GCP_WORKLOAD_IDENTITY_PROVIDER` と `GCP_SERVICE_ACCOUNT` が手順2の一覧と同じか確認します。main 以外のブランチから「Run workflow」した場合も失敗します（main だけ許可しているため）。
- **Deploy が SSH で失敗する**: VM が起動しているか（コンソールの「VM インスタンス」）確認します。`setup-github-deploy.sh` をもう一度実行すると権限を付け直せます。
- **初回のデプロイが「Tailscale に登録されていません」で止まる**: `TAILSCALE_AUTHKEY` が未登録か、期限切れ・使用済みです。新しいキーを作って登録し直し、もう一度「Run workflow」します。
- **料金が想定より高い**: 「お支払い」→「レポート」で項目を確認します。無料枠は us-west1 / us-central1 / us-east1 の e2-micro と標準永続ディスク（pd-standard）だけが対象です。
