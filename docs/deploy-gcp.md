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

## 1. 事前準備（ブラウザで）

1. **Google Cloud**: プロジェクトを作り、請求先アカウントをつなぎます。プロジェクトIDを控えてください。
2. **予算アラート**: 「お支払い」→「予算とアラート」で、月1,000円などの予算を作り、メール通知をオンにします（想定外の課金にすぐ気づけます）。
3. **Tailscale**: https://tailscale.com で無料アカウントを作り、使う PC・スマホに Tailscale アプリを入れてログインします。
   - 管理画面の **DNS** で **MagicDNS** と **HTTPS Certificates** をオンにします。
   - もう1人のユーザーは「Users」→「Invite users」で招待し、その人の端末にも Tailscale を入れてもらいます。
4. **イメージの公開設定**: このリポジトリの main に変更が入ると、GitHub Actions（Images）が `ghcr.io/shoru-sssssaaaaaa/aoiro-keiri-backend` と `-frontend` を作ります。最初の1回が終わったら、GitHub の自分のページ →「Packages」→ それぞれのパッケージ →「Package settings」→「Change visibility」で **Public** にします（リポジトリ自体が公開なので、中身はすでに公開されているものと同じです。帳簿のデータは含まれません）。
   - 非公開にしておきたい場合は、VM で `sudo docker login ghcr.io`（ユーザー名と `read:packages` 権限だけの Personal access token）をしてから次へ進んでください。

## 2. Google Cloud にリソースを作る（Cloud Shell で1回）

コンソール右上の「Cloud Shell をアクティブにする（>_）」を開いて実行します。バケット名は世界で一意にする必要があるので、末尾にランダムな文字を付けてください。

```sh
git clone https://github.com/shoru-sssssaaaaaa/aoiro-keiri.git && cd aoiro-keiri
PROJECT_ID=あなたのプロジェクトID BUCKET=keiri-backup-$(openssl rand -hex 4) deploy/gcp/create-infra.sh
```

最後に表示されるバケット名とコマンドを控えます。リージョンを変えるときは `REGION=us-central1 BUCKET_LOCATION=us-east1` のように指定します（無料枠は us-west1 / us-central1 / us-east1 だけ）。

## 3. VM の初期設定（1回）

```sh
gcloud compute ssh keiri --zone=us-west1-b --tunnel-through-iap
# ここから VM の中
sudo git clone https://github.com/shoru-sssssaaaaaa/aoiro-keiri.git /opt/aoiro-keiri
sudo BACKUP_BUCKET=作ったバケット名 APP_USERNAME=shota /opt/aoiro-keiri/deploy/gcp/setup-vm.sh
```

途中で次の2つが表示されます。

- **Tailscale のログイン URL**: 開いて自分の Tailscale アカウントで VM を登録します。
- **最初のシステム管理者のパスワード**: 控えておき、ログイン後に「アカウント」で変更してください。

最後に表示される `https://keiri.xxxx.ts.net` を、Tailscale を入れた PC・スマホで開くとアプリが使えます。スマホはホーム画面に追加しておくと便利です。2人目のユーザーは「システム管理」または「会社とメンバー」で作成します。

## 4. 更新（新しい版を使う）

GitHub で PR をマージすると、数分で新しいイメージができます。そのあと VM で:

```sh
gcloud compute ssh keiri --zone=us-west1-b --tunnel-through-iap
sudo /opt/aoiro-keiri/deploy/gcp/deploy.sh
```

**データは消えません。** 理由:

- 帳簿 DB（`/srv/keiri/data/postgres`）と証憑（`/srv/keiri/data/receipts`）は VM の永続ディスク上のフォルダにあり、コンテナを作り直しても残ります。
- `deploy.sh` はコンテナを入れ替えるだけで、データを消すコマンド（`docker compose down -v` など）は使いません。`docker compose` を直接実行せず、必ず `deploy.sh` を使ってください。
- `deploy.sh` は入れ替える前に、必ず Cloud Storage へバックアップします（`db/daily/keiri-日時-predeploy.dump`）。バックアップに失敗したらデプロイを中止します。
- DB のスキーマは起動時に Flyway が自動で更新します（データを残したまま列やテーブルを追加します）。

不具合があって前の版に戻したいときは、`/srv/keiri/.env` の `IMAGE_TAG` を戻したいコミットの SHA（GitHub のコミット一覧の英数字40桁）にして、もう一度 `deploy.sh` を実行します。最新に戻すときは `latest` にします。

## 5. バックアップの確認と復元

- 毎晩 3:00（日本時間）に自動で実行されます。結果は VM の `/var/log/keiri-backup.log`、最後に成功した日時は `/srv/keiri/backups/last-success` で確認できます。
- 手動で取る: `sudo /opt/aoiro-keiri/deploy/gcp/backup-to-gcs.sh manual`
- 中身の一覧: `sudo gcloud storage ls gs://バケット名/db/daily/`（コンソールの Cloud Storage からも見られます）
- **復元**: 戻す前に今の状態を `prerestore` としてバックアップしてから置き換えます。

```sh
sudo /opt/aoiro-keiri/deploy/gcp/restore.sh gs://バケット名/db/daily/keiri-20270105-030000.dump
```

- **VM ごと壊れたとき**: コンソールの「Compute Engine」→「スナップショット」から最新のスナップショットでディスクを作って VM を作り直すか、手順2〜3で新しい VM を作ってから `restore.sh` で戻します。
- 年に1回は、バケットから手元の PC にもダンプをダウンロードしておくと安心です（7年保存のため）。

## 6. 困ったとき

- **ログ**: `sudo docker compose --env-file /srv/keiri/.env -f /opt/aoiro-keiri/deploy/gcp/compose.yml logs --tail=100 backend`
- **遅い・落ちる（メモリ不足）**: VM を e2-small（メモリ2GB、月約12ドル）に変えます。コンソールで VM を停止 →「編集」→ マシンタイプを e2-small → 起動。データはそのまま残ります。`deploy/gcp/compose.yml` の `JAVA_OPTS` の `-Xmx` と `mem_limit` を増やすとさらに余裕が出ます。
- **スマホから開けない**: スマホの Tailscale アプリが接続中（Active）か確認します。
- **料金が想定より高い**: 「お支払い」→「レポート」で項目を確認します。無料枠は us-west1 / us-central1 / us-east1 の e2-micro と標準永続ディスク（pd-standard）だけが対象です。
