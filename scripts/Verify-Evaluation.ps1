[CmdletBinding(DefaultParameterSetName='Device')]
param(
    [Parameter(ParameterSetName='Device')]
    [string]$Adb='adb',
    [Parameter(Mandatory=$true,ParameterSetName='Receipt')]
    [string]$Receipt
)
# Read only the isolated lab receipt. Does not start an activity or access the diary app.
$ErrorActionPreference='Stop'
if($PSCmdlet.ParameterSetName -eq 'Device'){
    $text=@(& $Adb shell run-as tw.daybook.pocket.lab cat files/rag.jsonl)
    if($LASTEXITCODE){throw 'Cannot read isolated lab receipt'}
}else{
    if((Get-Item -LiteralPath $Receipt).Length -gt 262144){throw 'Unexpected receipt size'}
    $text=@(Get-Content -Encoding UTF8 -LiteralPath $Receipt)
}
if($text.Count -lt 80 -or $text.Count -gt 246){throw 'Unexpected event count'}
try{$items=@($text|ForEach-Object{ConvertFrom-Json -InputObject $_ -ErrorAction Stop})}
catch{throw 'Invalid lab output'}
# Keep the 1.7 sequence explicit. This checks consistency, not device attestation.
$phases=@('NO_INTERNET','caption','card','intent','diary','veto','consent','simulated_receipts',
          'skills','workflow','adaptive_eval','adaptive_flow') + @('score170')*72 +
          @('delta170')*3 + @('gate170','tasks170','manual170','network','PASS')
$new=$items[0].mode -ceq 'live180'
$baseline=$items[0].mode -ceq 'baseline180'
$personal=$items[0].mode -ceq 'live190'
if($personal){
    $phases=@('NO_INTERNET') + @('word190')*28 + @('ask190')*20 + @('word190')*8 + @('ask190')*8 +
        @('edit190')*20 + @('store190','correct190','network','PASS')
}
if($new){
    $phases=$phases[0..($phases.Count-3)] + @('intent180')*120 + @('enc180') + @('rank180')*32 +
        @('reminder180','network','PASS')
}
if($baseline){
    $phases=@('NO_INTERNET') + @('intent180')*120 + @('enc180') + @('rank180')*32 + @('network','PASS')
}
if($items.Count -ne $phases.Count){throw 'Run live190, live180 or live170 to completion first'}
$stages=@{}
for($i=0;$i -lt $phases.Count;$i++){
    $item=$items[$i]
    if($item.stage -cne $phases[$i]){throw "Unexpected event at index $i"}
    $stages[$phases[$i]]=$item
}
function Assert-LabFields($Event,[hashtable]$Expected){
    foreach($k in $Expected.Keys){
        $value=$Event.$k
        if($Expected[$k] -is [bool]){
            if($value -isnot [bool] -or $value -ne $Expected[$k]){throw "Invalid flag $k"}
        }elseif(($value -isnot [int] -and $value -isnot [long]) -or $value -ne $Expected[$k]){
            throw "Invalid count $k"
        }
    }
}
if(!$new -and !$baseline -and !$personal -and $items[0].mode -cne 'live170'){throw 'Expected live190, live180 or live170'}
Assert-LabFields $stages.network @{tx=0;rx=0}
if($personal){
    $path=Join-Path (Split-Path $PSScriptRoot) 'memory-core/src/test/resources/personal-190.txt'
    $frozen=@(Get-Content -LiteralPath $path -Encoding UTF8|Where-Object {$_ -and !$_.StartsWith('#')})
    $digest=[Security.Cryptography.SHA256]::Create()
    try{
        $hash=$digest.ComputeHash([Text.Encoding]::UTF8.GetBytes($frozen -join [char]10))
        if($frozen.Count -ne 84 -or [BitConverter]::ToString($hash).Replace('-','') -ne 'ff5f6f40eff63f48b06d542a4dd590e49b8a4f98f16924e5e79c9d878baa9795'){
            throw 'Frozen 1.9 receipt changed'
        }
    }finally{$digest.Dispose()}
    $shape=@{word190=@('set','i','expected','before','after','active');ask190=@('set','i','named','result')
        edit190=@('i','label','learned')}
    $sum=[ordered]@{}
    for($i=0;$i -lt 84;$i++){
        $row=$items[1+$i]
        $ref=$frozen[$i].Split(' ')
        $keys=@('stage','thermal','pssKiB')+$shape[$row.stage]
        if(Compare-Object $keys @($row.PSObject.Properties.Name) -CaseSensitive){throw "Unexpected 1.9 row shape at $i"}
        if($row.stage -cne 'edit190' -and $row.set -cne $ref[1]){throw "Set mismatch at $i"}
        $name="$($ref[0]) $($ref[1])"
        if(!$sum.Contains($name)){$sum[$name]=[pscustomobject]@{Split="1.9 $($ref[1])";Cases=0;Before=0;After=0;Lost=0;FalseAnswers=0}}
        $t=$sum[$name]
        $t.Cases++
        if($row.stage -ceq 'word190'){
            Assert-LabFields $row @{i=[int]$ref[2];expected=[int]$ref[3];before=[int]$ref[4];after=[int]$ref[5];active=($ref[6] -ceq '1')}
            if($row.before -eq $row.expected){$t.Before++;if($row.after -ne $row.expected){$t.Lost++}}
            if($row.after -eq $row.expected){$t.After++}
            if($row.after -ne -1 -and $row.after -ne $row.expected -and $row.after -ne $row.before){$t.FalseAnswers++}
        }elseif($row.stage -ceq 'ask190'){
            Assert-LabFields $row @{i=[int]$ref[2];named=($ref[3] -ceq '1');result=[int]$ref[4]}
            if($row.result -eq [int]$row.named){$t.After++}
            if($row.result -eq -1 -or ($row.result -eq 1 -and !$row.named)){$t.FalseAnswers++}
        }else{
            Assert-LabFields $row @{i=[int]$ref[2];label=($ref[3] -ceq '1');learned=($ref[4] -ceq '1')}
            if($row.label -eq $row.learned){$t.After++}elseif($row.learned){$t.FalseAnswers++}
        }
    }
    if(@($sum.Values|Where-Object {$_.Lost -or $_.FalseAnswers}).Count){throw 'Learned words harmed a result'}
    if($sum['W learned'].After-$sum['W learned'].Before -lt 10 -or $sum['A unseen'].After -lt 9 -or
       $sum['A silent'].After -ne 8 -or $sum['E edits'].After -lt 19){throw 'Below the declared 1.9 thresholds'}
    Assert-LabFields $stages.store190 @{reopened=$true;scoped=$true;sealed=$true;paused=$true;cleared=$true}
    Assert-LabFields $stages.correct190 @{reads=2;issued=0;once=$true;localHidden=$true;staleRejected=$true}
    $sum.Values
    return
}
if($new -or $baseline){
    # Bind both labs to the same frozen numeric outcomes, without card or query text.
    $path=Join-Path (Split-Path $PSScriptRoot) 'memory-core/src/test/resources/intelligence-180.txt'
    $paired=@(Get-Content -LiteralPath $path -Encoding UTF8|Where-Object {$_ -and !$_.StartsWith('#')})
    $digest=[Security.Cryptography.SHA256]::Create()
    try{
        $hash=$digest.ComputeHash([Text.Encoding]::UTF8.GetBytes($paired -join [char]10))
        if($paired.Count -ne 152 -or [BitConverter]::ToString($hash).Replace('-','') -ne '08c49be82d39e7a513493339de01ce81fe199959b3c4027e538d8b0f582f4f17'){
            throw 'Frozen 1.8 receipt changed'
        }
    }finally{$digest.Dispose()}
    function Test-IntelligenceKeys($Row,[string[]]$Fields){
        $keys=@('stage','thermal','pssKiB') + $Fields
        if(($Row.PSObject.Properties.Name | Where-Object {$_ -cnotin $keys}) -or
           ($keys | Where-Object {$_ -cnotin $Row.PSObject.Properties.Name})){throw 'Unexpected 1.8 row shape'}
    }
}
if($baseline){
    $encodes=16
    for($i=0;$i -lt 120;$i++){
        $a=$items[1+$i]
        $ref=$paired[$i].Split(' ')
        Test-IntelligenceKeys $a @('i','yes','no','label','before','signal','path')
        Assert-LabFields $a @{i=$i;label=($ref[2] -ceq '1');before=($ref[6] -ceq '1')}
        if($a.signal -ceq 'INDIRECT'){$encodes++}
        if($a.yes -isnot [string] -or $a.no -isnot [string] -or $a.yes -cne $ref[3] -or
           $a.no -cne $ref[4] -or $a.signal -cne $ref[5] -or
           $a.path -cnotin @('RULE','SEMANTIC','CLARIFY','SKIP') -or
           $a.before -ne ($a.path -cin @('RULE','SEMANTIC'))){throw "Changed baseline intent $i"}
    }
    Test-IntelligenceKeys $stages.enc180 @('encoded')
    Assert-LabFields $stages.enc180 @{encoded=$encodes}
    for($i=0;$i -lt 32;$i++){
        $a=$items[122+$i]
        $ref=$paired[120+$i].Split(' ')
        $keys=@('i','expected','order')
        if($i -lt 22){
            $keys+=@('live','read')
            Assert-LabFields $a @{live=[int]$ref[5];read=[int]$ref[7]}
        }
        Test-IntelligenceKeys $a $keys
        Assert-LabFields $a @{i=$i;expected=[int]$ref[2]}
        if($a.order -isnot [string] -or $a.order -cne $ref[3]){throw "Changed baseline rank $i"}
    }
    [pscustomobject]@{Split='1.7 baseline';Cases=120;Rankings=32;Encodes=$encodes}
    return
}
Assert-LabFields $stages.veto @{staleCard=$true;hiddenSource=$true;expired=$true;cancelled=$true}
Assert-LabFields $stages.consent @{cancelled=$true;duplicateBlocked=$true;revisionBlocked=$true;follow=$true}
Assert-LabFields $stages.simulated_receipts @{
    issued=3;received=2;unconfirmed=1;protectedDiaryBlocked=$true;manualOnly=$true;localBlocked=$true;lateIgnored=$true
}
Assert-LabFields $stages.skills @{registered=3;blocked=4;toolCalls=4;scopedFollow=$true;autoSent=0}
Assert-LabFields $stages.workflow @{
    tools=6;checks=3;received=2;policyBeforeRead=$true;revoked=$true;duplicateRejected=$true
    directDiaryBlocked=$true;redacted=$true;bounded=8
}
Assert-LabFields $stages.adaptive_eval @{legacyEncodes=520;candidateEncodes=53}
Assert-LabFields $stages.adaptive_eval.train @{hits=9;afterFalse=0}
Assert-LabFields $stages.adaptive_eval.check @{hits=5;afterFalse=0}
Assert-LabFields $stages.adaptive_flow @{reads=4;autoShares=0;fakeClassifications=1;models=1;shortcut=$true}
Assert-LabFields $stages.tasks170 @{turns=10;reads=4;retrievedFacts=2;autoShares=0;planSource=$true}
Assert-LabFields $stages.manual170 @{opens=1;reads=1;duplicateBlocked=$true;reasonChecks=11;autoShares=0}
$expected=Join-Path (Split-Path $PSScriptRoot) 'memory-core/src/test/resources/evaluation-170.txt'
$fixed=@(Get-Content -LiteralPath $expected -Encoding UTF8|Where-Object{$_ -and !$_.StartsWith('#')})
$digest=[Security.Cryptography.SHA256]::Create()
try{
    $hash=$digest.ComputeHash([Text.Encoding]::UTF8.GetBytes($fixed -join [char]10))
    if([BitConverter]::ToString($hash).Replace('-','') -ne '325164c1cde7ff89f9eb33b0885da5a230ae94c096cb428a56b3b079330f7474'){
        throw 'Frozen evaluation input changed'
    }
}finally{$digest.Dispose()}
$scores=@($items|Where-Object {$_.stage -ceq 'score170'})
if($scores.Count -ne 72 -or $fixed.Count -ne 72){throw 'Incomplete scores'}
$totals=@{}
for($i=0;$i -lt $scores.Count;$i++){
    $row=$scores[$i]
    $allowed='index','positive','signal','cue','yes','no','baseline','candidate','stage','thermal','pssKiB'
    if($row.PSObject.Properties.Name | Where-Object {$_ -cnotin $allowed}){throw "Unknown score field at $i"}
    Assert-LabFields $row @{index=$i}
    $ref=$fixed[$i].Split(' ')
    $split=if($i -lt 24){'calibration'}elseif($i -lt 40){'regression'}else{'challenge'}
    if($ref.Count -ne 9 -or $ref[0] -cne "$i" -or $ref[1] -cne $split -or
       $row.yes -isnot [string] -or $row.no -isnot [string] -or
       $row.positive -isnot [bool] -or $row.cue -isnot [bool] -or $row.baseline -isnot [bool] -or $row.candidate -isnot [bool] -or
       $row.positive -ne ($ref[2] -ceq 'recall') -or $row.signal -cne $ref[3] -or
       $row.cue -ne ($ref[4] -ceq 'personal') -or $row.yes -cne $ref[5] -or $row.no -cne $ref[6] -or
       $row.baseline -ne ($ref[7] -ceq 'yes') -or $row.candidate -ne ($ref[8] -ceq 'yes')){
        throw "Recheck fixture $i, model, runtime and device before accepting a baseline change"
    }
    if(!$totals.ContainsKey($split)){
        $totals[$split]=[pscustomobject]@{Split=$split;Cases=0;Before=0;After=0;Missed=0;FalseReads=0}
    }
    $t=$totals[$split]
    $t.Cases++
    if($row.positive){
        if($row.baseline){$t.Before++}
        if($row.candidate){$t.After++}else{$t.Missed++}
    }elseif($row.candidate){$t.FalseReads++}
    if(($row.positive -and $row.baseline -and !$row.candidate) -or
       (!$row.positive -and !$row.baseline -and $row.candidate)){throw "Regression at $i"}
}
if(($totals.regression.After-$totals.regression.Before) -lt 2){throw 'Insufficient improvement'}
$deltas=@($items|Where-Object {$_.stage -ceq 'delta170'})
$start=0
$j=0
foreach($name in 'calibration','regression','challenge'){
    $v=$totals[$name]
    Assert-LabFields $deltas[$j] @{
        start=$start;size=$v.Cases;before=$v.Before;after=$v.After;missed=$v.Missed;falseReads=$v.FalseReads
        lost=0;newFalse=0;safe=$true
    }
    $start+=$v.Cases
    $j++
}
Assert-LabFields $stages.gate170 @{
    encodes=84
    train=($totals.calibration.After-$totals.calibration.Before)
    history=($totals.regression.After-$totals.regression.Before)
    challenge=($totals.challenge.After-$totals.challenge.Before)
}
foreach($split in 'calibration','regression','challenge'){$totals[$split]}
if(!$new){return}
$trials=@($items|Where-Object stage -CEQ 'intent180')
$rankings=@($items|Where-Object stage -CEQ 'rank180')
$encodes=16
$old=0
$now=0
$miss=0
$falseReads=0
for($i=0;$i -lt 120;$i++){
    $a=$trials[$i]
    $ref=$paired[$i].Split(' ')
    Test-IntelligenceKeys $a @('i','yes','no','label','hit','cue','signal','path')
    Assert-LabFields $a @{i=$i;label=($ref[2] -ceq '1');hit=($ref[10] -ceq '1')}
    foreach($k in 'yes','no','signal','cue','path'){if($a.$k -isnot [string]){throw "Type mismatch at $i"}}
    if($ref[0] -cne 'I' -or $ref[1] -cne "$i" -or $a.yes -cne $ref[3] -or $a.no -cne $ref[4] -or
       $a.signal -cne $ref[7] -or $a.cue -cne $ref[8] -or $a.path -cne $ref[9]){throw "Intent mismatch at $i"}
    if($a.signal -ceq 'INDIRECT'){$encodes++}
    if($a.label){
        if($ref[6] -ceq '1'){$old++;if(!$a.hit){throw "Lost intent at $i"}}
        if($a.hit){$now++}else{$miss++}
    }elseif($a.hit){$falseReads++;if($ref[6] -ceq '0'){throw "New false read at $i"}}
    if($i -eq 71 -or $i -eq 119){
        $min=if($i -eq 71){5}else{3}
        if($now-$old -lt $min){throw 'Insufficient 1.8 recovery'}
        $name=if($i -eq 71){'1.8 historical'}else{'1.8 spoken'}
        [pscustomobject]@{Split=$name;Cases=$(if($i -eq 71){72}else{48});Before=$old;After=$now;Missed=$miss;FalseReads=$falseReads}
        $old=0;$now=0;$miss=0;$falseReads=0
    }
}
Test-IntelligenceKeys $stages.enc180 @('encoded')
Assert-LabFields $stages.enc180 @{encoded=$encodes}
Test-IntelligenceKeys $stages.reminder180 @('positive','quiet','attempts','offers','reads','issued','hidden','declined')
Assert-LabFields $stages.reminder180 @{
    positive=6;quiet=14;attempts=2;offers=1;reads=2;issued=0;hidden=$true;declined=$true
}
$old=0
$now=0
$noTarget=0
for($i=0;$i -lt 32;$i++){
    $row=$rankings[$i]
    $ref=$paired[120+$i].Split(' ')
    $keys=@('i','expected','order')
    if($i -lt 22){
        $keys+=@('live','read')
        Assert-LabFields $row @{live=[int]$ref[6];read=[int]$ref[8]}
    }
    Test-IntelligenceKeys $row $keys
    Assert-LabFields $row @{i=$i;expected=[int]$ref[2]}
    if($ref[0] -cne 'R' -or $ref[1] -cne "$i" -or $row.order -isnot [string] -or
       $row.order -cne $ref[4]){throw "Rank mismatch at $i"}
    if($row.expected -eq -1){
        $noTarget++
        if($row.order -cne '-'){throw "Unexpected offer at $i"}
    }else{
        if($ref[3].Split(',')[0] -ceq $ref[2]){$old++}
        if($row.order.Split(',')[0] -ceq $ref[2]){$now++}
        elseif($ref[3].Split(',')[0] -ceq $ref[2]){throw "Lost top hit at $i"}
    }
}
if($now-$old -lt 3 -or $noTarget -ne 10){throw 'Insufficient top-hit gain'}
[pscustomobject]@{Split='1.8 rank';Cases=32;Before=$old;After=$now;Missed=(32-$noTarget-$now);FalseReads=0}
