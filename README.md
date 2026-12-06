# ミガケル（Migakeru）

> 自分のこと、昨日より少し好きになる。

カタログから、自分でチャレンジを選ぶ習慣記録アプリです。「今日」の行をタップすると完了を記録できます。

## 使い方

- **今日** — チャレンジのTODOです。「チャレンジを選ぶ・変える」からカタログを開き、その中の「やり方図鑑を開く」から、からだ・みため・こころのヒントを読んで空き枠にその場で追加できます。最初は最大3つのチャレンジをセットできます。セット中はアプリを開かなかった日も含め、完了分を加点し、未完了1件につき1 pt減点します。組み合わせの変更は当日分から有効で、全て外した日は減点がなく、連続達成は途切れます。全て完了した日が3日続くと枠が増えます。
- **鏡** — 積み重ねと統計の画面です。積み重ねカード、ポイント・いまの連続・チャレンジ枠、日別・週別の振り返り（週ごとの一言つき）、卒業した習慣を見られます。右上の「プロフィール」ボタンから、目標、ヘルスケア連携（任意のHealth Connect）、今日の空の設定、プライバシーポリシー、記録の全消去を開けます。
- **今日の空** — 天気に合うおすすめを当日の枠外に追加できます。完了分だけ加点します。

## データの取り扱い

アカウント登録は不要です。手動の記録と一言メモは端末のアプリ内に保存し、Androidのバックアップと端末間転送から除外します。Health Connectは許可したデータを完了判定に使い、判定結果を端末に保存します。天気を使うと、概算位置の座標と端末のタイムゾーンをOpen-Meteoへ送信します。 [アプリに表示するプライバシーポリシー](app/src/main/assets/privacy_ja.txt) · [Open-Meteo](https://open-meteo.com/)

## ビルドと検証

Android SDK 36（`ANDROID_HOME` を設定）、JDK 17以上で実行します。Gradle 8.14.6はリポジトリのラッパーが取得するため、別途インストールは不要です。MacでもLinuxでも同じコマンドです。

```sh
./gradlew :app:testDebugUnitTest   # テスト（CIと同じ）
./gradlew assembleDebug lintDebug  # 必要に応じて
```

`build.sh` は作者の別VM（ローカルミラーと共有ビルドロック前提のパス）専用です。他の環境では使わず、上の `./gradlew` を使ってください。

プルリクエストと `main` へのpushでは、GitHub Actions（`.github/workflows/test.yml`）が同じテストを実行します。

画面テストでは、Robolectricが実行時にSDK 28・35のランタイムjarを必要とします。ネットワークに接続できる環境では、Maven Centralから自動で取得します。`.local/robolectric-deps/` がある環境（作者のVM）では、そこにあるjarをオフラインで使います。`.local/` がないgit worktreeでjarが見つからずに画面テストが落ちるときは、メインのcheckoutのディレクトリを指定します（コミット不要）。

```sh
ROBOLECTRIC_DEPS_DIR=/path/to/main-checkout/.local/robolectric-deps ./gradlew :app:testDebugUnitTest
```

必要なファイルと画像比較の手順は [UI検証](docs/UI_VERIFICATION.md) を参照してください。

`.local/signing.properties` と `.local/migakeru.keystore` がある場合、デバッグAPKにもその署名を使います。ファイルがない場合は通常のデバッグ署名を使います。

## 設計の記録

- [チャレンジとポイント](docs/CHALLENGE_SYSTEM_v0.7.0.md)
- [初回案内](docs/ONBOARDING_v0.3.0.md)
- [画面デザインの審査記録](docs/GLASS_REVIEW_v0.1.1.md)

## ライセンス

MIT License
