[CmdletBinding(DefaultParameterSetName='Device')]
param(
    [Parameter(ParameterSetName='Device')]
    [string]$Adb='adb',
    [Parameter(Mandatory=$true,ParameterSetName='Receipt')]
    [string]$Receipt
)
# Read only the isolated lab's numeric receipt. Does not start an activity or access the diary app.
$ErrorActionPreference='Stop'
if($PSCmdlet.ParameterSetName -eq 'Device'){
    $text=@(& $Adb shell run-as tw.daybook.pocket.lab cat files/rag.jsonl)
    if($LASTEXITCODE){throw 'Cannot read isolated lab receipt'}
}else{
    if((Get-Item -LiteralPath $Receipt).Length -gt 262144){throw 'Unexpected receipt size'}
    $text=@(Get-Content -Encoding UTF8 -LiteralPath $Receipt)
}
if($text.Count -lt 80 -or $text.Count -gt 120){throw 'Unexpected event count'}
try{$items=@($text|ForEach-Object{ConvertFrom-Json -InputObject $_ -ErrorAction Stop})}
catch{throw 'Invalid lab output'}
# Keep the 1.7 sequence explicit. This checks consistency, not device attestation.
$phases=@('NO_INTERNET','caption','card','intent','diary','veto','consent','simulated_receipts',
          'skills','workflow','adaptive_eval','adaptive_flow') + @('score170')*72 +
          @('delta170')*3 + @('gate170','tasks170','manual170','network','PASS')
if($items.Count -ne $phases.Count){throw 'Run live170 to completion first'}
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
if($items[0].mode -cne 'live170'){throw 'Expected live170'}
Assert-LabFields $stages.network @{tx=0;rx=0}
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
