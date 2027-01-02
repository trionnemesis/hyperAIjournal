# memory-core 1.9.0

這是獨立的 Kotlin/JVM 模組。每段對話各建立一個 `WorkflowEngine<T>`，它用 1.4 的 `ToolRegistry` 規劃與執行工具，沿用 1.3 的 `MemorySession` 處理追問、單筆授權與回執。`PolicyEngine` 限制可讀取的資料與交付額度，`snapshot()` 提供有限的觀測紀錄。正式程式只依賴 JVM 和 Kotlin 標準庫。

## 先驗證能帶走

在完整的拾日原始碼根目錄執行下列命令。第一條只讀取本目錄的 Gradle 設定，不會設定 Android。

```powershell
.\gradlew.bat -p memory-core check jar sourcesJar
.\gradlew.bat :memory-core:portableZip
```

第二條會用完整專案的建置環境，輸出 `memory-core/build/distributions/memory-core-1.9.0.zip`。封裝清單只含此模組的原始碼、測試、規格、說明、根目錄的 Gradle Wrapper，以及 `prebuilt/` 中的 JAR、原始碼 JAR 和虛構回放報告。報告可重新產生。解壓後進入 `memory-core-1.9.0` 執行下列命令。

```powershell
.\gradlew.bat check jar sourcesJar
Get-Content build/reports/replay/summary.json -Raw | ConvertFrom-Json | Select-Object complete,passed
```

也可以直接複製本目錄的 `src/`、`build.gradle` 和 `settings.gradle` 後執行 `gradle check jar sourcesJar`。獨立建置與回放不需 Android SDK、模型、帳號或 API 金鑰。使用 JDK 25、Gradle 9.4.1、Kotlin 2.4.0 驗證，JVM 目標為 17。第一次需下載建置工具與相依套件，備妥快取後可加 `--offline`。Windows 建議在純英數路徑解壓。若批次檔無法辨識路徑，改用 `java -jar gradle/wrapper/gradle-wrapper.jar check`，必要時以 `MEMORY_CORE_BUILD_DIR` 指向獨立的英數輸出目錄。macOS 與 Linux 使用 `./gradlew`。

## 兩分鐘試跑設備交接

解壓後執行 `.\gradlew.bat -q runExample`，或在拾日根目錄執行 `.\gradlew.bat -q -p memory-core runExample`。每次只處理一個虛構工單。輸入 `yes` 模擬同意，應顯示 `issued=1`、`received=1`。輸入 `edit` 會模擬預覽後版本改變，即使同意也不交付。輸入 `no` 或其他值取消，計數同樣為零。這裡沒有真實傳輸。可從 [Example.kt](src/test/kotlin/example/Example.kt) 改接自己的資料來源，正式 UI 應使用本人確認事件和真實服務回執。

再次執行 `.\gradlew.bat -q runExample --args=alternate`。同一個問題與 Skill 會從另一個資料提供者讀取工單，預覽由「更換風扇濾網」換成「檢查水泵指示燈」。兩個提供者都能用 `yes`、`edit`、`no` 核對授權行為。

用 `.\gradlew.bat -q runExample --args=disabled` 驗證未授權的宿主。應顯示 `DENIED`、`calls=0` 與 `issued=0`。這次不會提示輸入，使用者回答也無法開啟沒有授權的工具。

## 新增 Skill 和工具

以 [Example.kt](src/test/kotlin/example/Example.kt) 的 `handover` 為起點。宿主提供不可變的查詢 `Q` 與結果 `T`。

- 用 `ReadTool<I,T>` 定義固定代號、參數驗證器與唯讀查詢。查詢可暫停，讀取前由宿主核對實際資料範圍與版本。用 `Proposal` 回傳單筆候選和憑據。
- 讓 `AgentSkill<Q,T>` 的規劃函式只做純判斷。符合時用該工具的 `request(input)` 建立具型別的請求，不符合回傳 `null`。工具參數必須不可變。請勿把外來文字當成可執行的名稱。
- 將工具、Skill 和 `mapOf(skill.id to setOf(tool.id))` 一起傳給 `ToolRegistry`。代號須符合 `[a-z][a-z0-9._-]{0,47}`。重複註冊、授權給未知的 Skill 或工具會在建立時失敗。沒有授權的 Skill 不參與規劃。同名工具仍須是註冊時的實例。
- 同一輪只允許一項技能命中，並至多執行一次工具。權限錯配、參數無效、衝突、空結果、逾時或讀取失敗均停止。取消會向上傳遞。只有 `Outcome.READY` 會帶回可供核對的結果。匿名 `SkillTrace` 僅含狀態、註冊代號及工具執行次數。
- 只載入已審查、一起編譯的 Kotlin 程式碼。更換註冊表時取消舊工作並清除工作階段。模型、工具及規劃函式都不應持有簽署、傳輸或同意的權限。

## 移植到下一個專案

可直接引用 `prebuilt/memory-core-1.9.0.jar` 及相容的 Kotlin 標準庫，或引用 Gradle JVM 模組。完整、可執行的設備交接範例在 [Example.kt](src/test/kotlin/example/Example.kt)。舊專案仍可使用原本的 `MemorySession` 和 `ToolRegistry.dispatch`。要啟用政策和流程紀錄時，請把所有自動與手動交付集中到同一個 [WorkflowEngine](src/main/kotlin/tw/daybook/memory/WorkflowEngine.kt)。

1. 選定不可變的領域型別 `T`，例如 `WorkOrder`。建立工具與註冊表，接入自己的資料讀取器。
2. 建立 [PolicyEngine](src/main/kotlin/tw/daybook/memory/PolicyEngine.kt)。預設拒絕，只有註冊表與政策同時允許的組合能讀取。指定 `maxReads` 與 `maxDeliveries`。允許手動查詢或暫停後選私人資料時，分別設定 `manual` 和 `privateSelection`。只有 `inlineTools` 中的一般資料工具可直接在安全畫面預覽。分享文字上限可縮短，不能超過 120 個 UTF-16 單位。
3. 注入單調毫秒時鐘、當地日期與 `activeScope`。資料夾、帳號和 `LIVE` 或 `PAUSED` 模式屬於這個範圍。未在前景或權限失效時回傳 `null`。同一個流程的操作和回呼結果在同一序列執行，宿主負責控制背景 I/O、取消與逾時。
4. 用 `flow.begin(Utterance(...))` 接收新提問，同一段字幕以 `start` 和 `through` 標示起始及最後片段。舊字幕、重複事件或助理發言不觸發新查詢。每輪呼叫一次 `flow.dispatch(registry, turn) { input, previous -> … }`。只有實際接續前一筆時，工具才在 `Proposal` 設定 `follow=true`。預設 90 秒內最多追問四次。
5. 以 `flow.preview(turn)` 或政策允許的 `flow.preview(turn, inline=true)` 顯示完整單筆文字。暫停後本人手選才可用 `flow.manual(evidence, selected=true)`。一般、私人、敏感分別對應 `GENERAL`、`MANUAL`、`LOCAL`。敏感、過期與不合規文字均拒絕。只把當下有效的 `Preview` 留給畫面。取消呼叫 `flow.cancel(preview)`。
6. 本人明確同意才可呼叫 `flow.confirm(preview, recheck, transmit)`。先消耗這份預覽，再從原資料來源重讀。用不可變的 `Evidence.revision` 表示來源身分及修訂號，`until` 是開始失效的當地日期。無法核對就回傳 `null`。核心同時核對版本、全文、期限、可見性、資料範圍和工作階段。預設讀取與重驗的結果有效期各 4.5 秒。
7. `transmit` 是同步、單次、不可重試的交付回呼，應確認仍在前景與同一連線，再交給傳輸端。回傳 `true` 只代表已交給傳輸端。回傳 `false` 或丟出例外會結清為未確認。`confirm` 回傳的 `Handoff` 僅用於配對，收到有效回執才計為收到。等待中不能再交付，宿主應啟動 `receiptMs` 計時器，預設十秒。成功與逾時分別呼叫 `flow.receipt(id,true)` 和 `flow.receipt(id,false)`。回傳值代表有沒有結清相符的交付，實際狀態看 `flow.stats`。逾時才回來的成功事件列為未確認。不得保存或重送 `Delivery`。
8. 切換資料範圍、送音狀態、退到背景時撤下預覽、取消工作並呼叫 `flow.clear()`。取代政策用 `flow.replacePolicy(next)`，先前預覽會作廢。兩者都保留已消耗的額度和等待中的回執。關閉時呼叫 `flow.close()`，未結案的交付會列為未確認。新對話使用新流程。

### 觀測與停止原因

`flow.phase` 表示目前的查詢或確認進度，`flow.waiting` 獨立表示上筆交付是否仍等待回執。可以先接受新問題，上一筆未結清時不能再次交付。查詢失敗、取消、預算或政策拒絕、版本失效都會停止當前步驟。新回合重新判定，沒有自動重試。

[AgentObservability](src/main/kotlin/tw/daybook/memory/AgentObservability.kt) 提供 `flow.snapshot()`。事件只含固定階段、停止原因和耗時。預設保留最近 48 件，`historyLimit` 介於 0 與 128，設為 0 仍會計數並限制額度。讀取在工具開始執行時就計入，交付在發行單次憑據時就計入。未確認的傳輸仍消耗一次額度。總查詢時間包括意圖辨識與無結果的查詢，核對時間包含重新讀取。不含等待人員決定、語音處理、雲端往返或 API 價格。請勿自行把問題、工具參數、來源、預覽或例外內容加進紀錄。

核心無法隔離具備程序權限的惡意宿主。宿主必須對來源、實際人員操作和傳輸回報負責，已送出的資料無法收回。

## 可調整路由

在 `WorkflowEngine.dispatch` 的 `resolve` 回呼內使用 [AdaptiveRouter](src/main/kotlin/tw/daybook/memory/AdaptiveRouting.kt)，讓註冊表及讀取預算仍能提前阻止工作。將已排除敏感資料的判斷轉成 `IntentSignal`，以 `RoutingContext` 提供當下運算條件。核心只回傳 `RecallPath`。必須由宿主檢查 `maySearch`，再把同一輪查詢交給註冊表。工具、權限、預覽與回執仍要由流程核對。

| 訊號 | 路徑 | 允許進入讀取規劃 |
|---|---|---|
| 不允許或閒聊 | `SKIP` | 否 |
| 明確請求或已驗證的追問 | `RULE` 或 `FOLLOW` | 是 |
| 間接意圖 | 有條件地執行一次本機分類，通過時為 `SEMANTIC` | 只允許通過的結果 |
| 意義不明或分數接近 | `CLARIFY` 或 `REVIEW_DECISION` | 否，只能建議核對 |
| 資源不足或模型失敗 | 回傳空分數，走 `CLARIFY` | 否 |

`REVIEW_DECISION` 只會顯示建議。預設 `allowDecisionReview=false`。外部分類需要另一個 [DecisionApproval](src/main/kotlin/tw/daybook/memory/AdaptiveRouting.kt) 實例，每通一個。本人點選核對時呼叫 `review`，對話中斷或取消時呼叫 `cancel`。確認當下交給 `take` 比對同一份單行文字、修訂與連線狀態，90 秒內僅能使用一次，每通最多 12 次。授權失效就停止。宿主必須另外確認身分、目前畫面、真實點按、來源、敏感資料規則和費用。傳輸結果與日記分享的授權相互獨立。

試跑 `runExample --args=indirect` 可看到虛構分數通過、`probes=1` 且仍然停在人工確認。換成 `lowpower` 或 `review` 則沒有工具讀取或對外動作。也可傳入 `--args="alternate indirect"` 更換來源。範例不呼叫任何付費服務。

### 如何用評測調整

[RoutingEvaluation](src/main/kotlin/tw/daybook/memory/RoutingEvaluation.kt) 只接收人工標記及數值。範例以 Android lab 在虛構語料得到的 [40 筆分數](src/test/resources/intent-scores.txt) 重播。前 24 筆選擇門檻，後 16 筆只用於否決退步。以 0.65 和 0.06 為下限，校準先限制漏判，再最小化誤觸發，同分取變動較小的候選。凍結後新增的詢問對象規則另以 `outsideScope` 比對。數值改動不會自行生效，正式設定由宿主在審查後明確發布。

在解壓目錄執行下列命令。報告中 `hits` 是正確判斷要搜尋的次數，`missed` 是漏判，`beforeFalse` 和 `afterFalse` 是兩版誤觸發次數。這些都不代表有查到資料或雲端收件。

```powershell
.\gradlew.bat check
(Get-Content build/reports/replay/summary.json -Raw | ConvertFrom-Json).routing | ConvertTo-Json
```

[ShortcutTally](src/main/kotlin/tw/daybook/memory/ShortcutTally.kt) 提供 2 至 16 個固定本機選項的次數統計。使用 `empty` 或 `restore` 建立，選擇後以 `record` 取得新實例。總和達 12 後，下次先將各計數減半。選項領先目前捷徑兩次才更換。由宿主控制啟用、清除與儲存，僅用於無副作用的導覽，禁止以統計授權付費、錄音、寫入或外送。

## 1.7 的工作選擇

[AdaptiveWorkflow](src/main/kotlin/tw/daybook/memory/AdaptiveWorkflow.kt) 把宿主提供的本輪線索 `TaskCue` 轉成一項工作。以設備交接為例，`FACT` 可代表設備資料，`SUMMARY` 代表工單摘要，`PLAN` 代表工單的後續處理。

| 本輪例子 | 選擇 | 來源限制 |
|---|---|---|
| 查這個設備的規格 | `FACT` | 新工作，不引用舊紀錄 |
| 改看昨天的工單 | `SUMMARY` | 新查詢，捨棄設備資料的預覽 |
| 那下一步呢 | `PRIOR_PLAN` 轉為 `PLAN` | 只接受仍有效的工單脈絡 |
| 還有嗎 | `MORE` | 沿用上一項有效工作，沒有前題就停止 |
| 只聽我說、整理成草稿或任務矛盾 | `LISTEN`、`DRAFT` 或 `CLARIFY` | 顯示提示，不執行讀取或寫入 |

把選擇放進 `dispatch` 的解析回呼，只有核心交回有效前題時才可帶入先前工作。遇到 `linked=true`，具體工具仍須檢查來源、期限、修訂及可見性。只有 `task.reads` 為真才可規劃一個查詢。完整範例見 [Playback.work](src/test/kotlin/tw/daybook/memory/Replay.kt)，包含分開註冊的工具、實際呼叫次數和來源檢查。

`MemoryRecovery.route` 接受宿主事先過濾的線索及單次本機分類器。只有合格的間接問題且 `personalCue=true`，才會額外採用正分至少 0.60、分差至少 0.03 的判斷。門檻來自拾日的語料，其他專案請先用自己的資料驗證。沒有可信線索時傳 `false`，維持原本 0.65 及 0.06 的門檻。

若未匹配且工具呼叫為零，宿主可在核對資料類型及權限後提供本機補查。只有本人針對同一句點選後才呼叫 `flow.requestLocal(turn)`。它回傳一次性的 `UserLookup` 或空值。把新憑據的 `turn` 送回同一個 `flow.dispatch`，重新核對問題、工具與可用來源，不再執行意圖分類。關閉、撤銷、過期、已讀取或換題後不得用舊憑據。補查仍計入讀取額度，分享另需預覽、確認與回執。

## 1.9 的個人詞彙與影子評測

`PersonalVocabulary` 保存「聽成」與「應為」的對應。`confirm` 只應在使用者明確表示是哪個詞時呼叫，不可用同意分享或停留時間代替。累計兩次確認且 `replayPassed` 為真才生效，生效詞被 `reject` 一次就停用。`rewrite` 只回傳搜尋用的副本，來源真的含有原字時由宿主的 `attested` 擋下。發音判斷、加密存放與畫面由宿主負責。

`ShadowEvaluation.replay` 以可查來源本身產生正反例，沿用 `RetrievalQuality` 判斷是否有遺失或誤推。`compare` 只傳回相同、補回、改變或遺失，供 `ShadowTally` 累計，不含原文。

查無結果後，只有使用者點按才能呼叫 `WorkflowEngine.requestCorrection(ticket, words)`。它會傳回新的 ticket，每輪一次，沿用原本的政策、讀取額度與逐筆同意。舊 ticket 隨即失效。

## 1.8 的口語分流與提醒

[SemanticRouter 和 ReminderWindow](src/main/kotlin/tw/daybook/memory/Intelligence.kt) 可獨立使用。前者接收宿主已檢查過的意圖、資源狀態與線索，後者限制打斷使用者的頻率。核心不含中文語法、錄音、資料庫、排程器或網路呼叫。

- 宿主先排除敏感、拒絕、他人的陳述和通識問題。沒有可信線索就傳 `MemoryCue.NONE`。一般個人線索用 `PERSONAL`。記不得的表達與本人慣用物品、偏好或過去紀錄同時出現，才用 `SELF_RECALL`。後者在原策略外，允許正分至少 0.57 且負分領先不超過 0.05。這些是拾日使用的相似度，無法解讀為機率。其他領域先建立自己的反例和保留題。
- 在同一序列執行緒為每通建立一個 `ReminderWindow`，注入單調毫秒時鐘。經使用者選擇才 `enable(true)`。在 `flow.dispatch` 的可信任解析回呼內，先確認前景、可用來源與主題，呼叫 `tryStart(topic, allowed, flow.waiting)`。只有成功才規劃唯讀工具。每個主題只用一次，至少相隔 30 秒，一通最多嘗試兩次。查無資料也算一次。
- 主動候選由已登記的工具回傳 `Proposal.reminder(context, evidence)`。這類候選的 `flow.preview(ticket, inline=true)` 會遭拒，且不提供給下一輪作前題。宿主別直接顯示回傳的 context 或自動開啟預覽。使用者點開才呼叫 `flow.preview(ticket)`，取消時 `flow.cancel(preview)`，確認仍走原有的重驗及交付。
- 切換設定、背景或使用者略過時，宿主須清除畫面和未使用的授權並呼叫 `flow.clear()`。關閉功能另呼叫 `window.enable(false)`，通話結束呼叫 `window.close()` 及 `flow.close()`。同通不能重建新視窗取得更多嘗試。主題只留短期雜湊供去重，不要寫入分析紀錄。

[兩個領域的回放](src/test/kotlin/tw/daybook/memory/Replay.kt) 示範如何接工具。例子中的開關和按鈕來自固定測試事件，正式整合需宿主提供真實操作。若要換領域，只替換前端線索、來源與授權介面，保留政策、版本重驗與回執。

## 每次建置如何比較

[ContinuousEvaluation](src/main/kotlin/tw/daybook/memory/ContinuousEvaluation.kt) 比較對齊的正負標記、基準和候選三組布林值。單題原有命中變漏判或新增誤觸發就讓 `safe` 失敗。它只比較是否啟動檢索，不代表找到正確答案。執行 `check` 或 `portableZip` 會重播 [72 筆實機分數](src/test/resources/evaluation-170.txt)，並驗證三個分組、既有 76 組腳本及舊分數的一致性。Android 單元測試另核對原句與意圖線索。兩者均使用固定虛構資料。

```powershell
.\gradlew.bat check
if ($LASTEXITCODE) { throw 'Check failed' }
$r = Get-Content build/reports/replay/summary.json -Raw | ConvertFrom-Json
if (!$r.complete -or $r.passed -lt 176) { throw 'Incomplete replay' }
$r.evaluation | ConvertTo-Json
$r.intelligence | ConvertTo-Json -Depth 5
```

看 `evaluation` 下的 `calibration`、`regression` 和 `challenge`。1.7 依序補回 3、3、2 題。最後一組仍有 9 個漏判與 1 個誤觸發。輸入變更會中止回放。若加入新策略，請另建新版本題組，保留舊檔和比較結果，新增回放可附加在既有腳本後。前 88 組的內容與順序已固定。把以下案例加入檔案末尾，再跑一次 `check`，兩個領域的總通過數應由 176 到 178。完整檢查需同時確認當次建置的結束狀態。

```text
extra_review | 1/1 | OPT_IN=on HINT_ONE=fact PREVIEW=open CONFIRM=issued ACK=received CLOSE=closed
```

1.8 的 [intelligence-180.txt](src/test/resources/intelligence-180.txt) 保留 1.7 與 1.8 在同一裝置的配對結果。`I` 列只帶序號、標記、相似度和分流。`R` 列用該題陣列中從零起算的來源編號表示排序與實際工作流程的首筆，`-` 表示空排序，`-1` 表示無正解或無傳回，`-2` 表示此欄不適用。報告中的 `past` 和 `spoken` 共 120 筆，`cards` 和 `diary` 共 32 題。重播分數不會啟動 Android 模型。

1.9 的 [personal-190.txt](src/test/resources/personal-190.txt) 是實機上 84 筆虛構題的結果。`W` 列為套用前後的首筆與是否生效，`A` 列為詢問結果（1 問對詞、0 未詢問、-1 問錯詞），`E` 列為更正是否被學習。

[RetrievalQuality](src/main/kotlin/tw/daybook/memory/RetrievalQuality.kt) 接受依題號對齊的 `RankedResult`。第一名從 1 起算，0 代表前三名沒找到。有正解的問題計算首筆正確、前三名命中和平均倒數名次，無解問題則單獨計算誤推薦。比較會拒絕遺失舊首筆或前三名命中、新增誤推薦及倒數名次總分下降。例子中的 `liveCards` 包含意圖判斷，只衡量真正交給預覽的首筆。它和固定來源下的排序分開報告。

## 回放評測

對照 [Replay.kt](src/test/kotlin/tw/daybook/memory/Replay.kt) 與 [replay.txt](src/test/resources/replay.txt)。兩個虛構情境共用同一個執行器與同一批規格。要接新情境，加入一個 `Fixture<T>`，提供兩筆不同的固定資料和純文字呈現函式，再把它加入 `Replay.run()`。此處評測流程與授權，不評分真實模型檢索準確率。需要另測新檢索器及實際傳輸。

```text
cancel | 1/1 | ASK=match PREVIEW=open CANCEL=cancelled CONFIRM=blocked PREVIEW=open CONFIRM=issued ACK=received
```

每行依序是匿名案例代號、預期的檢索回呼與重驗回呼次數、預期每個事件的結果。這一列表示第一次取消後使用舊預覽確認會遭拒，再次預覽並同意才交付一筆。即使最後回答相同，多呼叫一次也算失敗。每次執行使用虛構時鐘、記憶與回執。檢查 `check` 成功、`complete=true` 及預期案例數，避免誤讀舊報告。1.9.0 保留前版 88 組腳本，再加 12 組更正後重查。100 組腳本各跑日記與設備交接，合計 200 組。報告只寫固定案例代號和執行統計，不回放真實錄音或私人日記。
