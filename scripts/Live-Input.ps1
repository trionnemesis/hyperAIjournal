[CmdletBinding()]
param([switch]$FixedDecisions)
$ErrorActionPreference='Stop'
Add-Type -AssemblyName PresentationFramework
$root=Split-Path $PSScriptRoot
$adb=Join-Path $root '.local\sdk\platform-tools\adb.exe'
$stateFile=Join-Path $root '.local\live-status.txt'
$server=Join-Path $root 'gateway\interactive.mjs'
$node=Join-Path $env:ProgramFiles 'nodejs\node.exe'
if (!(Test-Path $node)) { $node = (Get-Command node.exe -CommandType Application | Select-Object -First 1).Source }
if (!(Test-Path $adb)) { $adb = (Get-Command adb.exe -CommandType Application | Select-Object -First 1).Source }
$script:mapped=$false
$script:proc=$null
$script:next=$null
$script:outcome = 'WAITING'
function Set-DaybookState([string]$value) {
    if ($value -notmatch '^(WAITING|READY|HYBRID|DECISION_(ACCEPTED|LOW_CONFIDENCE|LOW_PROBABILITY|BAD_MODEL|BAD_SCHEMA|BAD_DISTRIBUTION|REFUSAL|TIMEOUT|CANCELLED|TRANSPORT|HTTP_401|HTTP_403|HTTP_429|HTTP_FAILURE|BAD_JSON)|REQUEST|HTTP_[0-9]{3}|UNAVAILABLE|EXPIRED|CANCELLED|FORMAT|NO_RESPONSE|INPUT_ERROR|DEVICE_ERROR|PORT_ERROR)$') { $value='UNAVAILABLE' }
    $script:outcome=$value
    if (Test-Path -LiteralPath (Split-Path $stateFile)) { [IO.File]::WriteAllText($stateFile,$value) }
}
function Disconnect-Daybook {
    if ($script:mapped) {
        & $adb reverse --remove tcp:47521 *> $null
        $script:mapped=$false
    }
    if ($script:proc -and !$script:proc.HasExited) { $script:proc.Kill() }
}
[xml]$x=@'
<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" Title="拾日 1.0.0｜Live 1.2 本機安全輸入" WindowStartupLocation="CenterScreen" Width="540" SizeToContent="Height" ResizeMode="NoResize" Topmost="True" Background="#F8F7F0" FontFamily="Microsoft JhengHei UI">
 <StackPanel Margin="30">
  <TextBlock Text="拾日    /    LIVE 1.2" FontWeight="Bold" FontSize="14" Foreground="#236D5C"/>
  <TextBlock Name="TitleLine" Margin="0,14,0,12" FontWeight="Bold" FontSize="24" Foreground="#173D35" Text="輸入現有的 OpenAI API Key"/>
  <TextBlock Name="Message" Foreground="#375A52" FontSize="15" TextWrapping="Wrap" LineHeight="25" Text="只供這次配對，不存檔。按下方按鈕後，請在手機輸入電腦顯示的 8 位配對碼。開始對話後原音會送到 OpenAI 並依用量計費。"/>
  <PasswordBox Name="Secret" Height="46" Margin="0,18,0,10" MaxLength="2048" Padding="10" FontSize="17" VerticalContentAlignment="Center" BorderBrush="#78B3A1" AutomationProperties.Name="OpenAI API Key"/>
  <TextBlock Name="Pin" FontSize="38" Foreground="#165C50" FontWeight="Bold" HorizontalAlignment="Center" Margin="0,8,0,10" Visibility="Collapsed"/>
  <TextBlock Name="Info" Text="請勿在手機或聊天中輸入 API Key。" TextWrapping="Wrap" Foreground="#88432D" FontSize="14" Margin="0,5,0,16"/>
  <StackPanel Orientation="Horizontal" HorizontalAlignment="Right">
   <Button Name="Close" MinWidth="85" Height="42" Margin="0,0,10,0" Padding="12,4" Content="取消" IsCancel="True" FontSize="15"/>
   <Button Name="Connect" MinWidth="150" Height="42" Padding="12,4" Content="產生配對碼" IsDefault="True" Foreground="White" Background="#175E50" BorderBrush="#175E50" FontSize="15"/>
  </StackPanel>
 </StackPanel>
</Window>
'@
$dialog=[Windows.Markup.XamlReader]::Load([System.Xml.XmlNodeReader]::new($x))
$secret=$dialog.FindName('Secret')
$titleLine=$dialog.FindName('TitleLine')
$message=$dialog.FindName('Message')
$pin=$dialog.FindName('Pin')
$info=$dialog.FindName('Info')
$connect=$dialog.FindName('Connect')
$exitBtn=$dialog.FindName('Close')
if($FixedDecisions){
    $server=Join-Path $root 'gateway\check-decisions.mjs'
    $stateFile=Join-Path $root '.local\decision-status.txt'
    $dialog.Title='拾日 1.0.0｜Decisions 本機安全輸入'
    $message.Text='僅送出最多 12 個固定虛構問題，依用量計費。不連手機，不啟動 Live。'
    $connect.Content='執行分類驗證'
}
$timer=[Windows.Threading.DispatcherTimer]::new()
$timer.Interval=[TimeSpan]::FromMilliseconds(200)
$dialog.Add_ContentRendered({$dialog.Activate()|Out-Null; $dialog.Topmost=$false; $secret.Focus()|Out-Null})
$exitBtn.Add_Click({$dialog.Close()})
$connect.Add_Click({
    if ($script:proc) {return}
    if ($secret.SecurePassword.Length -lt 18) {$info.Text='請確認金鑰完整，再按一次。';return}
    $connect.IsEnabled=$false
    try {
        if(!$FixedDecisions){
        if ((& $adb get-state 2>$null) -ne 'device') {Set-DaybookState 'DEVICE_ERROR';throw 'device'}
        & $adb reverse --no-rebind tcp:47521 tcp:47521 *> $null
        if($LASTEXITCODE -ne 0) {Set-DaybookState 'PORT_ERROR';throw 'port'}
        $script:mapped=$true
        }
        $pi=[Diagnostics.ProcessStartInfo]::new()
        $pi.FileName=$node
        $pi.Arguments='"'+$server+'"'
        if($FixedDecisions){$pi.Arguments+=' --fixed-only';$info.Text='正在驗證，請稍候…'}
        $pi.UseShellExecute=$false
        $pi.CreateNoWindow=$true
        $pi.RedirectStandardInput=$true
        $pi.RedirectStandardOutput=$true
        $pi.RedirectStandardError=$true
        foreach($item in @('NODE_OPTIONS','NODE_TLS_REJECT_UNAUTHORIZED','OPENAI_API_KEY','NODE_USE_ENV_PROXY')) {[void]$pi.EnvironmentVariables.Remove($item)}
        $script:proc=[Diagnostics.Process]::Start($pi)
        $script:proc.StandardInput.Write($secret.Password.Trim())
        $script:proc.StandardInput.Close()
        $secret.Clear()
        $script:next=$script:proc.StandardOutput.ReadLineAsync()
        $timer.Start()
    } catch {
        Disconnect-Daybook
        $secret.Clear()
        if($script:outcome -notmatch 'DEVICE_ERROR|PORT_ERROR') { Set-DaybookState 'INPUT_ERROR' }
        $info.Text='無法連接手機或啟動服務。請關閉視窗，讓拾日檢查連線。'
    }
})
$timer.Add_Tick({
  try {
    if (!$script:next -or !$script:next.IsCompleted) { return }
    $value=$script:next.Result
    if($FixedDecisions -and $value -match '^(complete|failed|missing_credentials|invalid_case|http_401|http_403|http_429|http_failure|bad_json|bad_model|bad_schema|bad_distribution|refusal|timeout|transport|cancelled|no_response) (\d{1,2}) (\d{1,2}) (\d{1,2}) (\d{1,2}) (\d{1,2})$'){
        $timer.Stop()
        $script:outcome='DONE'
        $info.Text="狀態 $($Matches[1])，請求 $($Matches[2]) 筆，符合 $($Matches[3]) / $($Matches[4]) 筆有效回答。低信心 $($Matches[5]) 筆，低機率 $($Matches[6]) 筆。"
        [IO.File]::WriteAllText($stateFile,$value)
        $exitBtn.Content='關閉'
    } elseif($value -match '^PAIR ([0-9]{8})$') {
        $secret.Visibility='Collapsed'
        $connect.Visibility='Collapsed'
        $titleLine.Text='在手機「Live 對話」輸入配對碼'
        $pin.Text=$Matches[1]
        $pin.Visibility='Visible'
        $message.Text='配對碼 5 分鐘內有效。請保持此視窗開啟，手機按「開始語音對話」，允許麥克風後說一兩句話。'
        $info.Text='聽到回覆後，按「結束並整理日記」。'
        Set-DaybookState 'READY'
        $script:next=$script:proc.StandardOutput.ReadLineAsync()
    } elseif($value -match '^(HYBRID|DECISION_(ACCEPTED|LOW_CONFIDENCE|LOW_PROBABILITY|BAD_MODEL|BAD_SCHEMA|BAD_DISTRIBUTION|REFUSAL|TIMEOUT|CANCELLED|TRANSPORT|HTTP_401|HTTP_403|HTTP_429|HTTP_FAILURE|BAD_JSON))$') {
        $titleLine.Text='Live 會話已建立'
        $message.Text='請保持視窗開啟以使用 Decisions。只有按確認的問題才會另送分類，最多 12 次。'
        $info.Text='通話結束請關閉視窗。狀態  '+$value
        # Only the fixed codes matched above. Never copy the pipe or the transcript.
        $receipt=Join-Path $root '.local\last-routing.txt'
        if(Test-Path -LiteralPath (Split-Path $receipt)){
            [IO.File]::WriteAllText($receipt,$value)
        }
        Set-DaybookState $value
        $script:next=$script:proc.StandardOutput.ReadLineAsync()
    } elseif($value -eq 'REQUEST') {
        $pin.Text=''
        $titleLine.Text='正在與 OpenAI 連線'
        $message.Text='請稍候。'
        Set-DaybookState 'REQUEST'
        $script:next=$script:proc.StandardOutput.ReadLineAsync()
    } else {
        $timer.Stop()
        $pin.Text=''
        $secret.Visibility='Collapsed'
        $connect.Visibility='Collapsed'
        $exitBtn.Content='關閉'
        Set-DaybookState $value
        if($value -eq 'HTTP_201') {
            $titleLine.Text='OpenAI 已建立會話'
            $message.Text='看到手機顯示「對話中」再開始發言。這個電腦視窗可以關閉。'
            $info.Text='請在手機結束並整理日記，確認內容後再保存。'
        } else {
            $titleLine.Text='連線服務已結束'
            $message.Text='未再發送請求。請關閉視窗，讓拾日檢查連線。'
            $info.Text='狀態  '+$script:outcome
        }
        if(!$script:proc.HasExited) {[void]$script:proc.WaitForExit(2000)}
        Disconnect-Daybook
    }
  } catch { $timer.Stop(); Set-DaybookState 'UNAVAILABLE'; $info.Text='服務中斷，請關閉視窗。'; Disconnect-Daybook }
})
Set-DaybookState 'WAITING'
try { [void]$dialog.ShowDialog() }
finally {
    $secret.Clear(); $pin.Text=''
    $timer.Stop()
    if($script:outcome -in 'WAITING','READY') { Set-DaybookState 'CANCELLED' }
    Disconnect-Daybook
}
