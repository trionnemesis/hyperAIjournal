[CmdletBinding()]
param([switch]$CheckOnly)
# Windows GUI for a single-owner Worker. Never pass credentials on a command line.
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot
$origin=[IO.File]::ReadAllText((Join-Path $root '.local\worker-origin.txt')).Trim()
if($origin -cnotmatch '^https://(daybook-[a-f0-9]{12})\.[a-z0-9-]{1,63}\.workers\.dev$'){throw 'Invalid Worker origin'}
$name=$Matches[1]
$tools=Join-Path $root '.local\tools110'
$wr=Join-Path $tools 'node_modules\wrangler\bin\wrangler.js'
$node=(Get-Command node.exe -CommandType Application|Select-Object -First 1).Source
if(!(Test-Path -LiteralPath $wr -PathType Leaf)){throw 'Wrangler is missing'}
$receipt=Join-Path $root '.local\enrollment.status'
function Set-EnrollmentStatus([ValidateSet('WAITING','UPLOADING','READY','FAILED','CLOSED','EXPIRED')][string]$Status){
    [IO.File]::WriteAllText($receipt,$Status)
}
function New-Enrollment {
    $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
    $digest=[Security.Cryptography.SHA256]::Create()
    try{
        $b=New-Object byte[] 1
        $digits=New-Object Text.StringBuilder
        while($digits.Length -lt 12){
            $rng.GetBytes($b)
            if($b[0] -lt 250){[void]$digits.Append([int]($b[0]%10))}
        }
        $code=$digits.ToString()
        $hash=[BitConverter]::ToString($digest.ComputeHash([Text.Encoding]::UTF8.GetBytes($code))).Replace('-','').ToLowerInvariant()
        $until=[DateTimeOffset]::UtcNow.AddMinutes(10)
        $settings=@{epoch=[guid]::NewGuid().ToString('N');sum=$hash;until=$until.ToUnixTimeMilliseconds()}|ConvertTo-Json -Compress
        return @{Code=$code;Value=$settings;Until=$until}
    }finally{$rng.Dispose();$digest.Dispose()}
}
Add-Type -AssemblyName PresentationFramework
[xml]$xaml=@"
<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" Title="拾日 1.1｜私人語音服務" Width="560" Height="520" WindowStartupLocation="CenterScreen" ResizeMode="NoResize" Background="#F8F7F0" FontFamily="Microsoft JhengHei UI">
  <StackPanel Margin="30">
    <TextBlock FontSize="23" FontWeight="Bold" Foreground="#13574C">連結你的手機</TextBlock>
    <TextBlock Margin="0,15,0,0" FontSize="15" TextWrapping="Wrap">確認下方是自己的 Cloudflare Worker。金鑰會存入這個服務的 Secret。重新設定會撤銷原本的裝置授權。</TextBlock>
    <TextBlock Name="Target" Margin="0,10,0,12" FontSize="14" TextWrapping="Wrap" Foreground="#13574C"/>
    <TextBlock FontSize="14">OpenAI API Key</TextBlock>
    <PasswordBox Name="Secret" Height="40" Margin="0,6,0,12" Padding="8" MaxLength="2048"/>
    <Button Name="Upload" Content="儲存至私人服務並產生登記碼" Height="42" Background="#13574C" Foreground="White" FontSize="15" IsDefault="True"/>
    <TextBlock Name="Info" Margin="0,15,0,0" FontSize="15" TextWrapping="Wrap" Foreground="#374E48">請勿貼入聊天。登記碼十分鐘內有效，限一支手機使用。</TextBlock>
    <TextBlock Name="Pin" FontSize="29" FontWeight="Bold" Foreground="#13574C" HorizontalAlignment="Center" Margin="0,10,0,0"/>
    <Button Name="Exit" Content="關閉" Height="34" Width="90" Margin="0,15,0,0"/>
  </StackPanel>
</Window>
"@
$form=[Windows.Markup.XamlReader]::Load((New-Object Xml.XmlNodeReader $xaml))
$secret=$form.FindName('Secret')
$upload=$form.FindName('Upload')
$info=$form.FindName('Info')
$pin=$form.FindName('Pin')
$closeButton=$form.FindName('Exit')
$form.FindName('Target').Text=$origin
$script:child=$null
$script:setup=$null
$script:busy=$false
$timer=New-Object Windows.Threading.DispatcherTimer
$timer.Interval=[TimeSpan]::FromSeconds(1)
if($CheckOnly){
    $sample=New-Enrollment
    $test=$sample.Value|ConvertFrom-Json
    if($sample.Code -notmatch '^\d{12}$' -or $test.sum -notmatch '^[a-f0-9]{64}$' -or $test.epoch -notmatch '^[0-9a-f]{32}$' -or !$pin -or !$secret){throw 'Unexpected setup format'}
    'Local UI and enrollment format verified'
    return
}
function Show-UploadError {
    $script:busy=$false
    $script:setup=$null
    $secret.Clear()
    $info.Text='服務未確認更新。請先檢查 Cloudflare 登入與網路，沒有自動重送。'
    $closeButton.IsEnabled=$true
    Set-EnrollmentStatus FAILED
}
$upload.Add_Click({
    if($script:busy -or !$upload.IsEnabled){return}
    if($secret.Password.Trim() -cnotmatch '^sk-[A-Za-z0-9_-]{16,2045}$'){
        $info.Text='請確認是完整的 OpenAI 金鑰。'
        return
    }
    $upload.IsEnabled=$false
    $secret.IsEnabled=$false
    $closeButton.IsEnabled=$false
    $script:busy=$true
    $info.Text='正在更新 Cloudflare Secret…'
    Set-EnrollmentStatus UPLOADING
    try{
        $script:setup=New-Enrollment
        $start=New-Object Diagnostics.ProcessStartInfo
        $start.UseShellExecute=$false
        $start.CreateNoWindow=$true
        $start.FileName=$node
        $start.WorkingDirectory=$root
        $start.Arguments='"'+$wr+'" secret bulk --config gateway/wrangler.jsonc --name '+$name
        $start.RedirectStandardInput=$true
        $start.RedirectStandardOutput=$true
        $start.RedirectStandardError=$true
        foreach($k in @('NODE_OPTIONS','NODE_TLS_REJECT_UNAUTHORIZED','OPENAI_API_KEY','CLOUDFLARE_API_TOKEN','CLOUDFLARE_API_KEY','CLOUDFLARE_EMAIL','CLOUDFLARE_AUTH_PROFILE','CLOUDFLARE_API_BASE_URL','CF_API_BASE_URL','CLOUDFLARE_ACCOUNT_ID')){
            [void]$start.EnvironmentVariables.Remove($k)
        }
        $start.EnvironmentVariables['WRANGLER_WRITE_LOGS']='false'
        $start.EnvironmentVariables['WRANGLER_LOG_SANITIZE']='true'
        $start.EnvironmentVariables['WRANGLER_SEND_METRICS']='false'
        $start.EnvironmentVariables['CLOUDFLARE_AUTH_USE_KEYRING']='true'
        $start.EnvironmentVariables['npm_config_prefix']=$tools
        $script:child=[Diagnostics.Process]::Start($start)
        $script:out=$script:child.StandardOutput.ReadToEndAsync()
        $script:err=$script:child.StandardError.ReadToEndAsync()
        $script:child.StandardInput.Write((@{OPENAI_API_KEY=$secret.Password.Trim();PAIR_SETUP=$script:setup.Value}|ConvertTo-Json -Compress))
        $script:child.StandardInput.Close()
        $secret.Clear()
        $script:limit=[DateTimeOffset]::UtcNow.AddSeconds(90)
        $timer.Start()
    }catch{Show-UploadError}
})
$timer.Add_Tick({
    if($script:busy){
        if(!$script:child.HasExited){
            if([DateTimeOffset]::UtcNow -gt $script:limit){
                try{$script:child.Kill()}catch{}
                $timer.Stop()
                Show-UploadError
            }
            return
        }
        $script:busy=$false
        $script:out=$null
        $script:err=$null
        if($script:child.ExitCode -ne 0){$timer.Stop();Show-UploadError;return}
        $info.Text='在手機選「聊一聊」→「第一次使用」，輸入下方 12 位數字。完成後即可關閉，電腦不需保持開機。'
        $pin.Text=$script:setup.Code -replace '^(.{4})(.{4})(.{4})$','$1  $2  $3'
        $closeButton.IsEnabled=$true
        Set-EnrollmentStatus READY
    }
    if($script:setup -and [DateTimeOffset]::UtcNow -ge $script:setup.Until){
        $timer.Stop()
        $pin.Text=''
        $script:setup=$null
        $info.Text='登記時限已結束。已連結的手機可繼續使用。'
        Set-EnrollmentStatus EXPIRED
    }
})
$closeButton.Add_Click({$form.Close()})
$form.Add_Closing({param($sender,$args) if($script:busy){$args.Cancel=$true}})
$form.Add_Closed({
    $timer.Stop()
    $secret.Clear()
    $pin.Text=''
    $script:setup=$null
    if($script:child){$script:child.Dispose()}
    Set-EnrollmentStatus CLOSED
})
Set-EnrollmentStatus WAITING
[void]$form.ShowDialog()
