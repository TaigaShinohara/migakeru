# UI検証

Robolectricで実際のActivityとレイアウトを起動し、Roborazziで登録済みの画面画像を照合します。

## 実行

`.local/robolectric-deps/` に Robolectric 4.16.1 が要求するランタイムを配置します。

- SDK 28 — `android-all-instrumented-9-robolectric-4913185-2-i7.jar`
- SDK 35 — `android-all-instrumented-15-robolectric-13954326-i7.jar`

```sh
gradle testDebugUnitTest assembleDebug lintDebug
```

ローカルミラーと共有ビルドロックを設定したVMでは、同じタスクを `./build.sh` から実行できます。

## 対象

- `MainActivityScreenTest` は初回案内、今日、カタログ、鏡、図鑑、わたしの画面と主要な操作を検証します。テスト用の固定時刻をActivityに渡し、表示日と挨拶を再現可能にしています。
- `WholeAppRegressionTest` はAPI 28での起動、下部のナビゲーションインセット、日付変更、Health Connectの失敗と再試行、連携解除、天気ボーナスの重複、一言の下書き、初回案内を検証します。
- 画像は `app/src/test/screenshots/` にあります。照合の差分許容は2%です。画面を変更した場合は、`ROBORAZZI_RECORD=1 gradle testDebugUnitTest` で画像を更新し、目視確認後に通常の照合モードで再実行します。

実機での操作感、画面読み上げ、健康データの実取得、位置情報と予報の取得、バックアップ・復元は別途実機で確認します。
