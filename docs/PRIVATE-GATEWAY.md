# 在自己的手機使用 Live 1.2

單一使用者、單部手機、Windows 與 Cloudflare Workers。只有初次部署、安裝、授權與金鑰輪替需要電腦。日常使用需要手機能上網，USB 不需接著。沒有部署也可以用離線功能。

## 1　準備工具

從倉庫根目錄執行，使用 Node.js 22.19 以上、npm、Windows PowerShell。先依 README 準備 Android 工具與模型。Wrangler 和 Windows 金鑰圈元件只是部署工具。鎖檔固定版本並覆蓋本機模擬器的 ws 版本，不是手機或 Worker 的執行相依。

```powershell
New-Item -ItemType Directory -Force .local/tools110 | Out-Null
Copy-Item gateway/tools/package*.json .local/tools110/
npm ci --prefix .local/tools110 --ignore-scripts --no-fund
npm audit --prefix .local/tools110
$env:npm_config_prefix=(Resolve-Path .local/tools110).Path
$env:CLOUDFLARE_AUTH_USE_KEYRING='true'
$env:WRANGLER_WRITE_LOGS='false'
$env:WRANGLER_SEND_METRICS='false'
$wr=(Resolve-Path .local/tools110/node_modules/wrangler/bin/wrangler.js).Path
node $wr login --device --browser --use-keyring --scopes account:read user:read workers_scripts:write
node $wr whoami
```

只授權本人管理的免費帳戶。若已有其他帳戶或憑證，請在獨立的使用者工作階段操作，確認預設 OAuth 帳戶正確。不要將授權連結、裝置碼、配對碼、輸出或機密放進 Git 或客服對話。不要在共享電腦執行。

## 2　驗證與部署

```powershell
node --test gateway/test.mjs gateway/decision-pilot.test.mjs gateway/hybrid.test.mjs gateway/private.test.mjs
node $wr deploy --config gateway/wrangler.jsonc --dry-run --outdir .local/worker-build
$env:NODE_PATH=(Resolve-Path .local/tools110/node_modules).Path
node scripts/check-worker.mjs
```

模擬器在本機執行，使用虛構金鑰和假上游。Windows 若無法啟動 SQLite，請使用可寫、純英數路徑的 TEMP 和 TMP。通過後再執行初次部署。若沒有 workers.dev 子網域，Wrangler 可能會註冊一個。保留同一個 Worker 名稱才會使用同一個裝置狀態。此步驟不需要 OpenAI 金鑰。

```powershell
$name='daybook-'+[guid]::NewGuid().ToString('N').Substring(0,12)
node $wr deploy --name $name --config gateway/wrangler.jsonc
```

把自己部署輸出的 HTTPS 根網址輸入下方的本機提示，結尾不含斜線。不要使用他人的服務。網址屬於路由資訊，會包含在自行建置的 APK 中，無法當成密碼。此設定檔不加入 Git。

```powershell
$origin=(Read-Host 'Worker HTTPS origin').Trim()
if($origin -cnotmatch ('^https://'+$name+'\.[a-z0-9-]+\.workers\.dev$')){ throw 'Unexpected origin' }
[IO.File]::WriteAllText((Join-Path $PWD '.local/worker-origin.txt'),$origin)
$env:DAYBOOK_GATEWAY=$origin
.\gradlew.bat :app:testPocUnitTest :app:assemblePoc :app:lintPoc
adb install -r app/build/outputs/apk/poc/app-poc.apk
```

再次建置要從同一個檔案讀回 `DAYBOOK_GATEWAY`，並保留原簽章。只有要更新既有 Worker 時才以原主機的第一段名稱執行 deploy。不要把不同使用者部署到同一個 Worker。

## 3　登記與驗收

1. 等 HTTPS 憑證生效，切勿略過 TLS 驗證。電腦從倉庫根目錄執行 `powershell.exe -NoProfile -STA -File .\scripts\Enroll-Private.ps1`。
2. 核對視窗的服務網址，只在遮蔽欄位輸入自己的 OpenAI 專案金鑰。送出時以標準輸入交給 Wrangler 一次更新兩個 Cloudflare Secrets。金鑰可被受信任的本機程序與 Worker 程式處理。請保持作業系統、部署工具與帳戶安全。
3. 拔掉 USB，手機選「聊一聊」→「第一次使用」，輸入 12 位登記碼。10 分鐘內有效，最多 5 次有效格式的錯誤嘗試。登記完成就能關閉電腦視窗。手機的 Keystore 私鑰不會交給服務端。
4. 用虛構內容短暫通話，檢查聽到的回覆與結束後草稿。服務端限制每 UTC 日 12 次授權交換，失敗的上游請求也計入。每通手機前景上限 5 分鐘。暫停送音仍可能計費。單一決策票只在當次通話記憶體內使用，服務端最長 5 分鐘、最多 12 次。這些控制無法取代 OpenAI 專案的費用監看。
5. 若重建後看不到連結入口，先檢查建置環境變數與網域格式。沒有模型仍能書寫，Live 需先完成 Gemma 檔案核對。若出現裝置失效，確認手機時間、服務端金鑰及是否曾輪替。

## 1.7 的分類診斷

私人服務和 USB 服務共用 [decision-pilot.mjs](../gateway/decision-pilot.mjs)。更新既有安裝時先更新原服務，再升級 App。保持原本帳戶、名稱、裝置空間、Secret 和登記世代。不要為了增加診斷重新登記。更新前後都應核對活動版本與綁定。若已有秘密輪替或資料變更，禁止盲目還原舊版本。

只有本人核對並同意的單行問題會傳入 `POST /decision`。回傳的工作建議 `intent` 搭配下列 `diagnostic`，不帶原文、分數、識別碼或供應商訊息。這些代號由拾日定義。

| 診斷 | Android 行為 |
|---|---|
| `accepted` | 依工作顯示建議。選到 `clarify` 請補充問題。只有 `recall` 會依原授權進入本機查詢 |
| `low_confidence`、`low_probability` | 信心或所選機率未滿 0.80。請說得更具體，或改手動查詢 |
| `refusal`、`bad_model`、`bad_schema`、`bad_distribution`、`bad_json` | 不採用結果，區分拒答、模型、格式、機率及解析問題 |
| `http_401`、`http_403`、`http_429`、`http_failure`、`transport` | 區分上游授權、限流、服務或傳輸問題。手機至服務的 HTTP 失敗另行顯示 |
| `cancelled`、`timeout` | 舊請求或逾時，不執行後續動作 |

每筆最多一次上游呼叫，服務端限時 5 秒，僅解析至多 128 KiB 的回應。票證、輪次與限額在發送前核對，回來後還要比對目前輪次與效期。1.6 手機仍可讀取相容的 `intent`。1.7 手機遇到舊服務、未知代號或不一致的組合，會保留本機搜尋選項，停下該次自動動作。完整診斷只顯示在本次通話或草稿，無須開啟雲端應用日誌。

## 撤銷與換機

手機遺失時，立即在該 Worker 的設定移除 `PAIR_SETUP` 並部署，阻止建立新工作階段。若懷疑金鑰外洩，請先在 OpenAI 撤銷舊金鑰，再更新 `OPENAI_API_KEY`。修改 Worker 無法收回先前已傳出的資料或保證立即切斷已建立的 WebRTC 連線。

換機或輪替時重新執行登記視窗，輸入金鑰會同時更新登記世代，舊手機不能再申請新票。若同一手機重設，請在「設定」選「重新登記手機」。不要還原包含舊授權的 Worker 版本或 Durable Object 快照。若不再使用雲端，撤銷金鑰並從 Cloudflare 移除專用服務。

## 安全邊界

- 端點可從網際網路連入。沒有持有已登記私鑰的裝置，不能取得通話票。服務未設定好時拒絕所有請求。
- Workers 只接收初次登記碼與公鑰、簽章與授權資訊、WebRTC 連線描述和經本人同意的分類問題。連線描述可能包含網路中繼資料。音訊、本人分享的摘錄由手機經 WebRTC 送往 OpenAI。
- Durable Object 只保留單一裝置公鑰、世代、限額、重放防護與授權摘要，過期憑證即使資料尚未被覆寫也無法使用。沒有設定應用程式日誌。雲端平台仍可能保存網路與管理中繼資料。
- 使用者自行負責裝置解鎖、雲端管理權限、可信任輸入環境、金鑰輪替及費用控管。不要在開放的多租戶服務直接採用此單人設計。

[Cloudflare Secret](https://developers.cloudflare.com/workers/configuration/secrets/) · [Workers 免費方案的 Durable Objects](https://developers.cloudflare.com/durable-objects/platform/pricing/) · [OpenAI GPT-Live](https://developers.openai.com/api/docs/guides/live)
