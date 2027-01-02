# memory-core 1.3.0

這是可獨立建置的 Kotlin/JVM 模組。它把「這一輪該接續什麼、還能否預覽、本人同意的是哪個版本、回執屬於哪次交付」放在同一個 `MemorySession<T>`。每個對話各用一個實例。資料查詢、畫面、模型與實際傳送由宿主提供。正式程式僅依賴 JVM 和 Kotlin 標準庫。

## 先驗證能帶走

在完整的拾日原始碼根目錄執行下列命令。第一條只讀取本目錄的 Gradle 設定，不會設定 Android。

```powershell
.\gradlew.bat -p memory-core check jar sourcesJar
.\gradlew.bat :memory-core:portableZip
```

第二條會用完整專案的建置環境，輸出 `memory-core/build/distributions/memory-core-1.3.0.zip`。封裝清單只含此模組的原始碼、測試、規格、說明、根目錄的 Gradle Wrapper，以及 `prebuilt/` 中的 JAR、原始碼 JAR 和虛構回放報告。報告可重新產生。解壓後進入 `memory-core-1.3.0` 執行下列命令。

```powershell
.\gradlew.bat check jar sourcesJar
Get-Content build/reports/replay/summary.json -Raw | ConvertFrom-Json | Select-Object complete,passed
```

也可以直接複製本目錄的 `src/`、`build.gradle` 和 `settings.gradle` 後執行 `gradle check jar sourcesJar`。獨立建置與回放不需 Android SDK、模型、帳號或 API 金鑰。使用 JDK 25、Gradle 9.4.1、Kotlin 2.4.0 驗證，JVM 目標為 17。第一次需下載建置工具與相依套件，備妥快取後可加 `--offline`。Windows 建議在純英數路徑解壓。若批次檔無法辨識路徑，改用 `java -jar gradle/wrapper/gradle-wrapper.jar check`，必要時以 `MEMORY_CORE_BUILD_DIR` 指向獨立的英數輸出目錄。macOS 與 Linux 使用 `./gradlew`。

## 兩分鐘試跑設備交接

解壓後執行 `.\gradlew.bat -q runExample`，或在拾日根目錄執行 `.\gradlew.bat -q -p memory-core runExample`。每次只處理一個虛構工單。輸入 `yes` 模擬同意，應顯示 `issued=1`、`received=1`。輸入 `edit` 會模擬預覽後版本改變，即使同意也不交付。輸入 `no` 或其他值取消，計數同樣為零。這裡沒有真實傳輸。可從 [Example.kt](src/test/kotlin/example/Example.kt) 改接自己的資料來源，正式 UI 應使用本人確認事件和真實服務回執。

## 移植到下一個專案

1. 選擇能承接追問的型別 `T`。日記可以用一個已採用的查詢結果，設備交接可以用一張工單。把 `MemorySession.kt` 保持獨立，宿主可引入 JVM 模組或加入 `prebuilt/memory-core-1.3.0.jar` 與相容的 Kotlin 標準庫。
2. 注入單調毫秒時鐘、使用者當地日期和 `activeScope`。用 `SessionScope` 指定資料範圍及 `LIVE` 或 `PAUSED`。未在前景或權限失效時回傳 `null`。同一執行個體的操作與回傳結果應在同一序列執行。耗時工作可切至其他執行緒，完成後切回。
3. 用 `begin(Utterance(...))` 接收本人輸入，將同一段的起始時間與最後片段時間分別放在 `start`、`through`。相同字幕、較早片段和助理發言不觸發重查。若同一句收到較早的字首，保留相同的 `through`，將它視為修訂。無效輸入清除原有預覽。收到新回合立即撤下舊畫面。
4. 對每個有效回合呼叫一次 `retrieve`。宿主依問題決定要不要讀資料、核對上一筆的可見性並回傳 `Proposal(context, evidence, follow)` 或 `null`。只有確實沿用上題才把 `follow` 設為 true。核心只記住通過檢查的建議。每輪預設有效 90 秒，連續追問上限 4 次。
5. `Evidence.revision` 必須是不可變且含來源身分與版本的值，例如「工單編號與修訂號」。`text` 為本人看到的單筆文字，最多 120 個 UTF-16 單位。`until` 為開始失效的當地日期。`GENERAL` 可推薦，`MANUAL` 僅在暫停且本人主動挑選時用 `manual(item, selected=true)`，`LOCAL` 一律拒絕。檢索結果、語音文字或模型輸出不得代替點按。
6. `preview` 只顯示 `Preview.text`。取消時呼叫 `cancel`。本人明確確認後才呼叫 `authorize`，在回呼裡重讀最新可見版本，若刪除、權限消失或不可核對，回傳 `null`。確認先消耗再重讀，無法重用。預設檢索和重驗各有 4.5 秒的結果有效期，宿主還須實作工作取消與逾時。
7. 同一個對話的傳輸介面只接受成功產生的 `Delivery`，立即交付一次。保留 `id` 在本機配對回執。等候期間不能再分享，確認或逾時用 `receipt(id, received)`，不可自動重送。傳輸失敗也要結清為未確認。宿主應拒絕重複交付，不得保存或跨對話使用 `Delivery`。收到回執只能證實對應服務已回報接收。
8. 暫停、恢復、切換資料範圍、退到背景時撤下預覽、取消工作並呼叫 `clear()`。這一步也涵蓋範圍暫時改變又變回原值的情況。對話結束呼叫 `close()`，未結案的交付會列入未確認。只顯示 `stats` 的計數。不要記錄查詢、資料範圍、來源、預覽或私密回覆。

核心沒有系統權限，必須信任宿主正確執行讀取、本人同意及實際傳輸。惡意宿主可以繞過呼叫，這套流程無法提供程序隔離，亦無法收回已經送出的內容。

## 回放評測

對照 [Replay.kt](src/test/kotlin/tw/daybook/memory/Replay.kt) 與 [replay.txt](src/test/resources/replay.txt)。兩個虛構情境共用同一個執行器與同一批規格。要接新情境，加入一個 `Fixture<T>`，提供兩筆不同的固定資料和純文字呈現函式，再把它加入 `Replay.run()`。此處評測流程與授權，不評分真實模型檢索準確率。需要另測新檢索器及實際傳輸。

```text
cancel | 1/1 | ASK=match PREVIEW=open CANCEL=cancelled CONFIRM=blocked PREVIEW=open CONFIRM=issued ACK=received
```

每行依序是匿名案例代號、預期的檢索回呼與重驗回呼次數、預期每個事件的結果。這一列表示第一次取消後使用舊預覽確認會遭拒，再次預覽並同意才交付一筆。即使最後回答相同，多呼叫一次也算失敗。每次執行使用虛構時鐘、記憶與回執。檢查 `check` 成功、`complete=true` 及預期案例數，避免誤讀舊報告。1.3.0 含 24 組腳本，在日記與設備交接合計 48 組。報告只寫代號、回呼與回執數量，不回放真實錄音或私人日記。
