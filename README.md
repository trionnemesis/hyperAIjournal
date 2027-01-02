# 拾日 · hyperAIjournal

Android 的台灣繁體中文私人日記。可以直接書寫、離線口述、查詢日記或使用選配的 Live 語音對話。日記儲存為 Obsidian 可讀的 Markdown，長期記憶卡在手機另行加密。

**1.5.0 個人測試版** · Android 12 以上、arm64-v8a。PoC 使用本機測試簽章，僅供個人測試。不同電腦的測試簽章通常不同，避免為換簽章直接移除含有記憶的安裝。

## 使用方式

1. 在設定中選擇本機資料夾並匯入 [Gemma 4 E2B LiteRT-LM](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/6e5c4f1e395deb959c494953478fa5cec4b8008f) 的 gemma-4-E2B-it.litertlm。依模型條款自行取得，檔案大小 2,588,147,712 bytes。App 驗證 SHA-256 後才載入。
2. **記下來**　打字或離線口述，校對草稿再儲存。手機嘗試從摘要提出一句記憶建議，若與舊偏好衝突會提示核對。可直接略過。來源與模型判斷都可能有誤。
3. **聊一聊**　可直接問本機日記，或在已登記的手機上使用 Live 1.2。問起過去時，手機會依你的設定自動找記憶。按「預覽」看一筆，再按「同意分享一次」，過程中麥克風仍開啟。需要安靜核對、手選私人卡、校對問題或使用 Decisions 時可暫停送音。
4. **回顧一下**　手機先找近 90 天的共同主題，找不到才擴至 365 天。Gemma 4 自動對照有出處的片段並提出反思問題。沒有共同主題時只顯示近期摘要。可展開選單自選期間、搜尋日記或查看主題關聯。

長期記憶可新增、更正、遺忘、設定期限或建立密碼加密備份。一般卡可在手機上推薦，私人卡需手動選取，敏感卡和到期卡禁止分享。預設為私人。實際分享仍需單筆確認。

週、月回顧和跨日整理使用日記資料，不自動將記憶卡或反思當作新日記。

### 快速使用

在空白的「記下來」首頁，已選擇日記資料夾就能直接點「問我的日記」或「我的長期記憶」。輸入文字後會隱藏這些捷徑。

已匯入模型並登記私人服務的手機還會顯示「快速 Live」。先看清原音、計費與本次搜尋範圍，點「同意付費並開始 Live」後才連線。若已開啟一般卡搜尋，符合的一般卡全文會直接出現在通話畫面，按「同意分享一次」只送出該筆，按「不分享」即收起。**旁人可能看到一般卡全文，麥克風也仍在送音。** 在公共場合可從「聊一聊」進入，等你按預覽才顯示。日記摘錄仍要主動預覽，私人卡須暫停後手選。

在已完成設定的測試手機上，從首頁開始 Live、逐筆核准兩張一般卡到結束取得草稿，必要點按從 8 次降到 4 次。兩個本機捷徑也各從 2 次降到 1 次。詳見[測量條件與限制](docs/SDD-150.md#操作與真人語音)。

### 在通話中追問

問「我喜歡什麼顏色的風箏？」後，如果有符合的一般卡，一般入口會出現預覽按鈕，快速入口會直接預覽。說「還有別的嗎？」可找下一筆。若問「上週我有去公園跑步嗎？」則會查日記，接著可問「那這週呢？」或「下一步呢？」。未同意前，Live 無法從手機讀到這些資料。說話的原音仍會傳出，請勿在預覽時唸出想保密的內容。

手機用本輪本人字幕、本機規則與 BGE 判斷是否查詢。追問從上次實際找到的來源延續，最多連續 4 次，90 秒過期。每輪最多一則提示。點「自動找記憶 · 開」可關閉本通搜尋。說「別查了」、換話題、暫停或結束也會清除自動脈絡。語音辨識與主題判斷可能漏掉或誤判，仍可手動查詢。未連結到卡片的日記也可能含私密片段，分享前請確認全文。

### 自動搜尋範圍與本通分享紀錄

可在「聊一聊」的「自動搜尋範圍」勾選一般記憶卡、日記摘要、日記下一步。預設三項開啟，可全部關閉。連線前會列出這通的搜尋範圍。關閉自動搜尋後仍能暫停送音手動挑選。查日記時手機仍會核對隱藏和保護規則，所有分享都要逐筆確認。

每通最多自動讀取 48 次、交付 12 筆。自動推薦、手動選卡與校對後的日記摘錄共用單筆授權和交付額度。點「不分享」後仍可重新預覽。點「同意分享一次」後，手機會重新核對來源、版本與可見性。通話與草稿頁會顯示等待確認、Live 已確認收到和未確認的筆數。收件回執無法保證內容已被朗讀。若未確認，請勿重複分享。可在草稿頁展開「查看本通處理紀錄」，核對手機讀取、候選、重驗、阻擋、逾時和失敗次數。紀錄不含問題或摘錄，離開草稿就清除，不寫入日記。

### 將記憶流程帶到另一個專案

[獨立 Kotlin/JVM 模組](memory-core/README.md) 提供可插拔的 Agent Skills 與具型別的 Tool Registry。1.5 的 `WorkflowEngine` 統一處理追問、預覽、單次授權、重驗和回執，`PolicyEngine` 控制讀取範圍與交付額度，`snapshot()` 提供不含原文的階段、停止原因與耗時。工具與權限由宿主明確註冊，僅允許已審查且一同編譯的程式碼。資料來源和傳輸由宿主接入。只測核心可以跳過 Android SDK、模型和雲端設定。以下第一條命令執行虛構日記及設備交接的 100 組回放，第二條在完整建置環境產生可攜 ZIP。

```powershell
.\gradlew.bat -p memory-core check jar sourcesJar
.\gradlew.bat :memory-core:portableZip
```

## 從原始碼建置

準備 Node.js 22.19 以上、JDK 25、Android SDK Platform 36、Build Tools 36.0.0 和 platform-tools。設定 JAVA_HOME、ANDROID_HOME。建議使用純英數專案路徑。Gradle Wrapper 已固定版本及校驗碼。

```powershell
node scripts/prepare-assets.mjs
node --test gateway/test.mjs gateway/decision-pilot.test.mjs gateway/hybrid.test.mjs gateway/private.test.mjs
.\gradlew.bat :memory-core:check :app:testPocUnitTest :app:lintPoc :app:assemblePoc
adb install -r app/build/outputs/apk/poc/app-poc.apk
```

macOS 或 Linux 使用 ./gradlew。模型下載是獨立、明確執行的建置步驟。請勿跳過，否則離線檢索、語音辨識或朗讀將缺少必要檔案。另有 debug、lab 測試變體，兩者使用相同的測試套件名稱，lab 不含網路權限。不要將測試變體當作主程式。

## 選用雲端互動

**手機獨立使用**　先依[私人語音服務設定](docs/PRIVATE-GATEWAY.md)部署在本人管理的 Cloudflare 帳戶，建置前指定 `DAYBOOK_GATEWAY`。安裝後將手機登記一次即可。每通以手機 Keystore 簽署請求，取得限用一次、綁定該次 SDP 的 45 秒授權。OpenAI 金鑰不會交給手機。若未設定這個環境變數，建置結果只有離線與 USB 方式。

**USB 備援**　Windows 電腦安裝 Node.js 22 和 adb，使用可信任 USB 連線並確認 Android 偵錯授權。開啟 Live-Input.cmd，只在遮蔽視窗輸入自己的 OpenAI API 金鑰，手機只輸入一次性配對碼。需要有對應模型存取權與額度。使用 USB 時，電腦程序需要保持開啟，結束後請關閉。不要把金鑰放在 Kotlin、資源、Git、備份或配對碼欄位。

- [Live](https://developers.openai.com/api/docs/guides/live) 會把麥克風原音傳給 OpenAI，依實際使用計費；每通前景上限五分鐘。暫停送音不等於停止計費。可在手機查看相關記憶，核對後單筆授權。雲端可能朗讀該內容。
- [Decisions](https://developers.openai.com/api/docs/guides/decisions) 僅在本人另行核准後分類問題，最多 12 次。低信心時可直接使用手機查詢。雲端不能自主讀寫筆記庫。
- USB 備援的電腦端只在 loopback 提供配對與分類，透過 adb reverse 使用 47521。授權電腦和輸入法屬信任邊界。這個個人測試流程不適用於對外開放服務。完成測試後可以撤銷 USB 偵錯授權。

## 隱私與限制

- 原始日記和另存的回顧是未加密 Markdown。筆記庫及檔案提供者可能同步。記憶卡與原始日記有不同的生命週期。更正或遺忘日記衍生卡會排除整篇來源；不會刪除原文、已分享的內容或舊備份。
- 解除授權只隱藏這個資料夾的卡片。清除 App、移除安裝或金鑰失效可能造成永久遺失。備份只包含卡片和來源排除標記；還原需要空的記憶庫與正確密碼。請保管密碼並管理舊備份。
- 確認後才會永久記住。到期卡保留供本人續期或遺忘。建議與衝突偵測是啟發式輔助，不能保證完整理解時間、否定、同音詞或敏感性。

## 模型與授權

權重不隨原始碼發布。[下載腳本](scripts/prepare-assets.mjs) 固定模型版本並核對 SHA-256。來源包括 [BGE](https://huggingface.co/BAAI/bge-small-zh-v1.5)、[Xenova ONNX](https://huggingface.co/Xenova/bge-small-zh-v1.5)、[Zipformer](https://huggingface.co/csukuangfj/sherpa-onnx-zipformer-ctc-small-zh-int8-2025-07-16) 和 [MeloTTS](https://huggingface.co/csukuangfj/vits-melo-tts-zh_en)。相關第三方聲明保留於 app/src/main/assets。使用或散布前請核對各模型及相依套件條款。

[1.5 設計決策與驗收](docs/SDD-150.md) · [1.4 設計決策與驗收](docs/SDD-140.md) · [1.3 設計決策與驗收](docs/SDD-130.md) · [1.2 設計決策與驗收](docs/SDD-120.md) · [1.1 設計決策與驗收](docs/SDD-110.md) · [1.0 設計決策與驗收](docs/SDD-100.md)
