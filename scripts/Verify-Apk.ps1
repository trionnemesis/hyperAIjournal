[CmdletBinding()]
param(
    [string]$BuildDir=$env:DAYBOOK_BUILD_DIR,
    [string]$Sdk=$env:ANDROID_HOME,
    [string]$Jdk=$env:JAVA_HOME
)
# Offline verification of all three APKs. No keystore, USB device or user data access.
$ErrorActionPreference='Stop'
if(!$BuildDir){$BuildDir=Join-Path (Split-Path $PSScriptRoot) 'app\build'}
if(!$Sdk -or !$Jdk){throw 'Set ANDROID_HOME and JAVA_HOME.'}
$tools=Join-Path $Sdk 'build-tools\36.0.0'
$cert=$null
Add-Type -AssemblyName System.IO.Compression.FileSystem
foreach($variant in @('poc','lab','debug')){
    $pkg='tw.daybook.pocket'
    if($variant -ne 'poc'){$pkg+='.lab'}
    $apk=Join-Path $BuildDir "outputs\apk\$variant\app-$variant.apk"
    $sign=@(& "$Jdk\bin\java.exe" --enable-native-access=ALL-UNNAMED -jar "$tools\lib\apksigner.jar" verify --verbose --print-certs $apk)
    if($LASTEXITCODE -or $sign -notcontains 'Verified using v2 scheme (APK Signature Scheme v2): true'){throw 'Signature failure'}
    $current=@($sign|Where-Object {$_ -match '^Signer #\d+ certificate SHA-256 digest: [a-f0-9]{64}$'})
    if($current.Count -ne 1 -or ($cert -and $current[0] -ne $cert)){throw 'Variant signer mismatch'}
    $cert=$current[0]
    & "$tools\zipalign.exe" -c -P 16 4 $apk
    if($LASTEXITCODE){throw 'Alignment error'}
    $manifest=(& "$tools\aapt2.exe" dump xmltree $apk --file AndroidManifest.xml) -join [Environment]::NewLine
    if($LASTEXITCODE -or !$manifest.Contains('package="'+$pkg+'"') -or
        $manifest -notmatch 'versionName[^\n]*="1\.9\.0"' -or $manifest -notmatch 'versionCode[^\n]+=21\b' -or
        $manifest -notmatch 'android:allowBackup[^=]+=false'){throw 'Wrong manifest or backup enabled'}
    $permissions=@(& "$tools\aapt2.exe" dump permissions $apk | Where-Object {$_ -match '^uses-permission:'})
    if($LASTEXITCODE){throw 'Unable to inspect permissions'}
    $expected=@('android.permission.RECORD_AUDIO','android.permission.MODIFY_AUDIO_SETTINGS',
        "$pkg.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    if($variant -ne 'lab'){$expected+='android.permission.INTERNET'}
    $want=@($expected|ForEach-Object {"uses-permission: name='$_'"})
    if(Compare-Object $want $permissions -CaseSensitive){throw "Unexpected permissions in $variant"}
    foreach($name in @('MemoryActivity','RecallActivity','WeekActivity','MonthActivity','PersonalActivity','CardsActivity','WordsActivity','BackupActivity')){
        if($manifest -notmatch ('tw\.daybook\.pocket\.'+$name+'[^\n]*\r?\n[^\n]+exported[^=]+=false')){
            throw "Non-private activity $name"
        }
    }
    if($variant -eq 'poc' -and $manifest -match 'ProbeActivity|LoopbackActivity|HumanVoiceActivity|android:debuggable'){
        throw 'Test entry point in end user build'
    }
    if($variant -eq 'lab'){
        foreach($name in @('OfflineProbeActivity','RagProbeActivity','HumanVoiceActivity')){
            $pattern='tw\.daybook\.pocket\.'+$name+'[^\n]*\r?\n[^\n]+permission[^=]+="android.permission.DUMP"'
            if($manifest -notmatch $pattern){throw "Missing or unprotected lab harness $name"}
        }
    }elseif($manifest -match 'HumanVoiceActivity|RagProbeActivity|OfflineProbeActivity'){
        throw 'Microphone lab activity in another build type'
    }
    if($variant -eq 'debug' -and !$manifest.Contains('LoopbackActivity')){throw 'Missing WebRTC harness'}
    $expectedAssets=@{
        'bge/bge-q8.onnx'='15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc'
        'bge/vocab.txt'='45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c'
        'melo/melo-q8.onnx'='f085f5079e05f039b800aeb542f5253c26a303211b0c6465d0d9387977855a63'
        'melo/lexicon.bin'='1a2847bc644ecb175dff608df3e42984cd8cd2d5cb70ee5e1f7bfe4186fe7f61'
        'melo/LICENSE.txt'='88a50e5a02bbc2a5c2f084dc19da751aa97b1690f5fda76cd8005c8634d1ca70'
        'zipformer/model.int8.onnx'='32e5f17cc9a77d480f8d94bda97b7cc7a40965b6651b35385813f561a74129c8'
        'zipformer/tokens.txt'='6fed8c6c248516f38e7faa19404b57413e8ce259f1cbc1fa4aebc86eac32fdfd'
        'zipformer/LICENSE.txt'='cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30'
    }
    $zip=[IO.Compression.ZipFile]::OpenRead($apk)
    try {
        foreach($pair in $expectedAssets.GetEnumerator()){
            $stream=$zip.GetEntry("assets/$($pair.Key)").Open()
            try {
                if((Get-FileHash -InputStream $stream -Algorithm SHA256).Hash -ne $pair.Value){
                    throw 'Invalid pinned offline assets'
                }
            }finally{$stream.Dispose()}
        }
        $unexpected=@($zip.Entries | Where-Object {
            $_.FullName -match '\.(litertlm|pem|jks|p12|wav|pcm|dbf|jsonl|keystore|env)$|^lib/(?!arm64-v8a/)' -or
            $_.FullName -match '(^|/)(personal-190\.txt|intelligence-180\.txt|evaluation-170\.txt|intent-scores\.txt|replay\.txt|summary\.json)$'
        })
        if($unexpected.Count){throw 'Unexpected packaged content'}
        # A source-set mistake can include test classes in a release without a manifest change.
        $challenge=$false
        $intelligence=$false
        $dex=@($zip.Entries|Where-Object { $_.FullName -match '^classes\d*\.dex$' })
        foreach($entry in $dex){
            $reader=[IO.StreamReader]::new($entry.Open(),[Text.Encoding]::UTF8)
            try{$body=$reader.ReadToEnd()}finally{$reader.Dispose()}
            if($body.Contains('/PersonalCases;') -or $body.Contains('/IntelligenceCases;') -or $body.Contains('我一時想不起來我平常喝的茶')){$intelligence=$true}
            if($body.Contains('/Challenge170;') -or $body.Contains('我想不起來我最愛喝的果汁')){$challenge=$true}
            $body=$null
        }
        if(!$dex.Count -or $intelligence -ne ($variant -eq 'lab') -or $challenge -ne ($variant -eq 'lab')){throw 'Evaluation fixture in unexpected build'}
    }finally{$zip.Dispose()}
    [PSCustomObject]@{Variant=$variant;Package=$pkg;Permissions=$permissions.Count;SignatureV2=$true;EncoderPinned=$true;VoicePinned=$true;Assets=$expectedAssets.Count}
}
