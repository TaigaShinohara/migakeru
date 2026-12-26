# UI検証

Robolectricで実際のActivityとレイアウトを起動し、Roborazziで登録済みの画面画像を照合します。

## 実行

`.local/robolectric-deps/` に Robolectric 4.16.1 が要求するランタイムを配置します。

- SDK 28 — `android-all-instrumented-9-robolectric-4913185-2-i7.jar`
- SDK 35 — `android-all-instrumented-15-robolectric-13954326-i7.jar`

```sh
./gradlew testDebugUnitTest assembleDebug lintDebug
```

ローカルミラーと共有ビルドロックを設定したVMでは、同じタスクを `./build.sh` から実行できます。

## 対象

- `MainActivityScreenTest` は初回案内、今日、カタログ、鏡、図鑑、プロフィールの画面と主要な操作を検証します。テスト用の固定時刻をActivityに渡し、表示日と挨拶を再現可能にしています。
- `WholeAppRegressionTest` はAPI 28での起動、下部のナビゲーションインセット、日付変更、Health Connectの失敗と再試行、連携解除、天気ボーナスの重複、一言の下書き、初回案内を検証します。
- `HabitJourneyTest` は月曜と日曜の判定、最初の服と刺繍、初回案内から別の習慣を選ぶ経路、休みの短縮防止、再開、通知の消去と遅配、日付の巻き戻し、過去の週の内訳を検証します。
- `CatalogJourneyTest` は入力エラー、絞り込み中の作成、満枠時の入れ替えと保留、削除、日付変更を検証します。
- `HealthPermissionTest` は項目別の許可と非対応、失敗時の再試行、手動完了、未確認分の減点除外を疑似データで検証します。
- 画像は `app/src/test/screenshots/` にあります。通常の実行は画像を**照合**し（`roborazzi.test.verify=true`）、差分が全画素の2%を超えると失敗します。2%は、相棒のアニメーションの揺らぎを吸収しつつ、空白画面（ほぼ100%差）や主要部品の欠落を確実に検出する幅です。失敗時は `app/build/outputs/roborazzi/` に `*_actual.png` と `*_compare.png` が出ます。ゴールデンは Gradle の入力に含めてあるため、画像の差し替えでもテストが再実行されます。
- 意図して画面を変えたときだけ、`ROBORAZZI_RECORD=1 ./gradlew testDebugUnitTest` でゴールデンを再記録し、差分を目視確認してコミットします。他のPRと画像が競合したら、最新のmainを取り込んだうえで再記録し直します。

実機での操作感、画面読み上げ、健康データの実取得、位置情報と予報の取得、バックアップ・復元は別途実機で確認します。
