[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$Destination)
# Materialize a separate 1.7 working tree. No ADB, account, network, release signing or data access.
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$old=[IO.Path]::GetFullPath($Destination)
if(Test-Path -LiteralPath $old){throw 'Use a new destination outside the current checkout'}
if($old.StartsWith($root+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){
    throw 'Use a new destination outside the current checkout'
}
$pin='aed8d1bf2e3c368593888fd75f434719b5b54629'
$evaluation='app/src/evaluation/kotlin/tw/daybook/pocket'
$lab='app/src/lab/java/tw/daybook/pocket'
if((Get-FileHash -LiteralPath "$root/$evaluation/IntelligenceCases.kt").Hash -ne 'B2F9CF4EFFFD457D7BC38C3345CC783A3E496DE55D3FEE555340BA30BCC4759B'){
    throw 'Unexpected 1.8 fixture bytes. Check Git line endings.'
}
$assets='bge/bge-q8.onnx','melo/melo-q8.onnx','melo/lexicon.bin','zipformer/model.int8.onnx'
foreach($asset in $assets){
    if(!(Test-Path -LiteralPath "$root/app/src/main/assets/$asset")){throw 'Prepare the pinned assets first'}
}
git -C $root clone --local --no-checkout --no-hardlinks -- $root $old
if($LASTEXITCODE){throw 'Local checkout failed'}
git -C $old checkout --detach $pin
if($LASTEXITCODE -or (git -C $old rev-parse HEAD) -ne $pin){throw 'The 1.7 commit must be available locally'}
foreach($asset in $assets){
    Copy-Item -LiteralPath "$root/app/src/main/assets/$asset" -Destination "$old/app/src/main/assets/$asset"
}
Copy-Item -LiteralPath "$root/$evaluation/IntelligenceCases.kt","$root/$evaluation/IntelligenceSources.kt" -Destination "$old/$evaluation"
Copy-Item -LiteralPath "$PSScriptRoot/Baseline180.kt" -Destination "$old/$lab"
$p="$old/$lab/RagProbeActivity.kt"
$src=[IO.File]::ReadAllText($p).Replace('setOf("live170"','setOf("baseline180","live170"')
$src=$src.Replace('"bench160" ->','"baseline180" -> Baseline180.run(applicationContext,::step)' + [char]10 + '                        "bench160" ->')
[IO.File]::WriteAllText($p,$src,[Text.UTF8Encoding]::new($false))
$p="$old/app/build.gradle"
[IO.File]::WriteAllText($p,[IO.File]::ReadAllText($p).Replace("applicationIdSuffix = '.lab'","applicationIdSuffix = '.baseline180'"),[Text.UTF8Encoding]::new($false))
git -C $old diff --exit-code --quiet HEAD -- app/src/main memory-core
if($LASTEXITCODE){throw '1.7 production sources changed'}
'Prepared isolated baseline. Use a separate build directory and assemble only :app:assembleLab.'
