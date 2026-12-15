param([Parameter(Mandatory)][uri]$BaseUrl,[Parameter(Mandatory)][string]$ProtocolFile,[string]$PdfToText='pdftotext')
$ErrorActionPreference='Stop'
if(-not $BaseUrl.IsLoopback){throw 'Use the isolated local development API.'}
# Match the original PDF so a renamed file cannot select another division or season.
$protocols=@{
    '0D475F51AAFF8001213CB44BAC462DB41D936F513BAC1CC11AA8FC89E44345A1'=@{id='women-fs';size=6;bonus=35;solos=48}
    '164893E1037DCABDF8953A9184307EF614553EC117A8D78EE42EB1D0058A5754'=@{id='women-sp';size=3;bonus=12;solos=23}
    'F95E8E2EE7F820780AB76D9B15EF326D9620BE3E10D9FB1D856B79799023A961'=@{id='men-fs';size=6;bonus=34;solos=46}
    '9250E091AC61A6FCC9D295153743BA64BFE65B7417E0C15C2573AB704CD2425E'=@{id='men-sp';size=3;bonus=12;solos=22}
    # 2025 and 2026 Grand Prix Finals, senior and junior singles
    'D14DBA414CF1B279AA35E3B4EB1538B046DD308510BEFA8FEF0DE7BC705ABD18'=@{season='2025-26';id='junior-men-fs';bonus=18}
    'C125F89B6AF8E4F379E3A76002B2C96EA8E0D9C9369ABE27DCB2A096903677F7'=@{season='2025-26';id='junior-men-sp';bonus=5}
    '05144246FE875088636DD574E0F4593450BE323204725476C5744640D1B1542F'=@{season='2025-26';id='junior-women-fs';bonus=18}
    '62EFD6AC5976A74FC0808F15A7798C2E614C7637A883E504F10723B9BACD52B4'=@{season='2025-26';id='junior-women-sp';bonus=6}
    '0CAAF42159C3F16764B3B1DBFB76AB446B081FC5C3000610017A96136E404F12'=@{season='2025-26';id='senior-men-fs';bonus=16}
    'F29897469C2F68B637C558DF4A976CD229370D903585ECD43AF52F846E3F182C'=@{season='2025-26';id='senior-men-sp';bonus=5}
    '36B01A217A5E8571CC2C9D3EDEE7DF2F536C4F9CBF6419F7DF503F6D3FC43F41'=@{season='2025-26';id='senior-women-fs';bonus=18}
    'C0C3ACCA8DB5230B569814FEB3B690557CB41A61068ED2ED0F19A3A30632A315'=@{season='2025-26';id='senior-women-sp';bonus=6}
    '65778E01560CFF378D9AB3ACC8F43EE2B2D10D98BEAB0B246C83A181E8CBED67'=@{season='2026-27';id='junior-men-fs';bonus=18}
    '545B1D2B2BDA05A7308A820D51355FB1DA6ACC9769A6CF6A07567401A77DFA56'=@{season='2026-27';id='junior-men-sp';bonus=6}
    '5F80A5D976B46EC4A8657456B75DCA885C25E604BDC985CD9941247B7A39FFF4'=@{season='2026-27';id='junior-women-fs';bonus=18}
    'F2F15BFFC6C6D2D72FD3A86741FDEDEE261520E1C30442449E44F6ED082BE8E5'=@{season='2026-27';id='junior-women-sp';bonus=6}
    '99F3376640453227A7CF1E56A69DF7F4D6EC3AB86896C599F6B64C7B28DCE8EB'=@{season='2026-27';id='senior-men-fs';bonus=18}
    '392F338F6F173C2392E67AAD0E5127373A07A7A5B84BE436277AAEA1F3A5F737'=@{season='2026-27';id='senior-men-sp';bonus=6}
    'F420E848F53993F04C5FBA973BEB30D720EA086906403ABA9F8D32DF9D0BB1A6'=@{season='2026-27';id='senior-women-fs';bonus=18}
    'BE531E9C9D0320047C1C215BC5BB4DDC022C2EAB5A474A7266D31204571F08D2'=@{season='2026-27';id='senior-women-sp';bonus=6}
}
$protocol=$protocols[(Get-FileHash -LiteralPath $ProtocolFile -Algorithm SHA256).Hash]
if(!$protocol){throw 'Expected a singles judges protocol from 2026 Skate Canada or the 2025/2026 Grand Prix Final.'}
if($protocol.season){
    $profileId="isu-$($protocol.season)-$($protocol.id)"
    $event="$($protocol.season.Substring(0,4)) Grand Prix Final"
    $size=if($protocol.id.EndsWith('-sp')){3}elseif($protocol.season -eq '2025-26'){7}else{6}
    $programCount=6
}else{
    $profileId="isu-2026-27-senior-$($protocol.id)"
    $event='2026 Skate Canada'
    $size=$protocol.size
    $programCount=12
}
$lines=& $PdfToText -layout -enc UTF-8 $ProtocolFile -
if($LASTEXITCODE -ne 0){throw 'The official PDF could not be read.'}
$api=$BaseUrl.AbsoluteUri.TrimEnd('/')+'/api/v1'
$headers=@{Authorization='Bearer '+(Invoke-RestMethod -Method Post -Uri "$api/dev/session").token}
$culture=[Globalization.CultureInfo]::InvariantCulture
function ConvertTo-ProtocolDecimal([object]$Value){
    # Invoke-RestMethod uses Double for fractional JSON numbers. Its shortest round-trip
    # text preserves the actual value sent without introducing binary float noise.
    if($null -eq $Value){throw 'Missing protocol value.'}
    $text=if($Value -is [double]){$Value.ToString('R',$culture)}else{[Convert]::ToString($Value,$culture)}
    return [decimal]::Parse($text,$culture)
}
$cache=@{}
$rows=0
$bonusRows=0
$correct=0
$jumps=[System.Collections.Generic.List[object]]::new()
foreach($line in $lines){
    if($line -notmatch '^\s*(?<pos>\d+)\s+(?<action>[1-5](?:Lz|Lo|[AFST])[qe!<*]*(?:\+(?:1?Eu|A|[1-5](?:Lz|Lo|[AFST])[qe!<*]*))*(?:\+(?:SEQ|REP|COMBO))?)\s+(?:F\s+)?(?:[qe!<*,]+\s+)?(?<bv>\d+\.\d\d)\s+(?<x>x\s+)?-?\d+\.\d\d\s'){continue}
    $jump=[pscustomobject]@{
        Position=[int]$Matches.pos
        Code=$Matches.action
        BV=[decimal]::Parse($Matches.bv,$culture)
        Bonus=[bool]$Matches.x
    }
    $jumps.Add($jump)
    # A standalone BASE lookup cannot determine group values, zero-credit or +REP calls.
    if(!$protocol.solos -or $jump.Code -match '[+*]'){continue}
    $code=$jump.Code
    $factor=1d
    if($jump.Bonus){$factor=1.10d;$bonusRows++}
    if(-not $cache.ContainsKey($code)){
        $question=[uri]::EscapeDataString("$code 的基础分是多少？")
        # The curated expert pack has one scope. Use it only to read the common singles
        # Scale of Values (2786). Score each program under its own profile below.
        $answer=Invoke-RestMethod -Headers $headers -Uri "$api/knowledge/expert?competitionKey=isu-2026-27-senior-women-fs&q=$question"
        if($answer.status -ne 'matched' -or $answer.answers.Count -ne 1 -or $answer.evidence[0].sourceUrl -notmatch '#page=\d+' -or
                $answer.answers[0].text -notmatch 'BASE[）)]\s*为\s*([0-9]+\.[0-9]+)'){throw "No cited BASE reply for $code"}
        $cache[$code]=[decimal]::Parse($Matches[1],$culture)
    }
    $rows++
    if([decimal]::Round($cache[$code]*$factor,2) -eq $jump.BV){$correct++}else{throw "Official protocol mismatch for $code."}
}
if($protocol.solos -and $rows -ne $protocol.solos){throw "Unexpected number of eligible rows: $rows"}
if($jumps.Count -ne $programCount*$size -or @($jumps | Where-Object Bonus).Count -ne $protocol.bonus){
    throw "Unexpected number of jumps or bonus markers for $profileId."
}
$programs=0
for($offset=0;$offset -lt $jumps.Count;$offset+=$size){
    $expectedTotal=0d
    $lastPosition=0
    $expectedViolation=$false
    $elements=for($i=0;$i -lt $size;$i++){
        $jump=$jumps[$offset+$i]
        if($jump.Position -le $lastPosition){throw 'Unexpected protocol row order.'}
        $lastPosition=$jump.Position
        $expectedTotal+=$jump.BV
        # * and +REP are expected consequences. Never pass either to the engine as an input.
        # +COMBO identifies the intended SP combination with its second jump missing.
        if($jump.Code -match '\*|\+(REP|COMBO)$'){$expectedViolation=$true}
        $parts=($jump.Code -replace '\*|\+(SEQ|REP|COMBO)$','') -split '\+'
        $type=if($jump.Code.EndsWith('+SEQ')){'SEQUENCE'}
            elseif($parts.Count -gt 1 -or $jump.Code.EndsWith('+COMBO')){'COMBINATION'}
            else{'SINGLE'}
        # Times are synthetic. The public protocol reports the phase, not takeoff seconds.
        $start=if(!$jump.Bonus){15}elseif($size -eq 3){85}elseif($profileId.Contains('-junior-')){110}else{125}
        @{id="e$i";type=$type;jumps=@($parts);plannedStartSeconds=$start+10*$i}
    }
    $body=@{ruleProfileId=$profileId;elements=$elements} | ConvertTo-Json -Depth 6 -Compress
    $evaluation=Invoke-RestMethod -Uri "$api/scoring/evaluate" -Method Post -ContentType 'application/json' -Headers $headers -Body $body
    if(!$evaluation.scoreComplete -or !$evaluation.checksComplete -or $evaluation.hasViolations -ne $expectedViolation -or
            $evaluation.elements.Count -ne $size -or (ConvertTo-ProtocolDecimal $evaluation.evaluatedTotal) -ne $expectedTotal){
        $issues=($evaluation.checks | Where-Object status -NE 'SATISFIED' | ForEach-Object code) -join ','
        throw "Program $($programs+1) expected $expectedTotal, received $($evaluation.evaluatedTotal) over $($evaluation.elements.Count) rows. Checks: $issues."
    }
    for($i=0;$i -lt $size;$i++){
        $actual=$evaluation.elements[$i]
        $jump=$jumps[$offset+$i]
        if($actual.elementId -ne "e$i" -or (ConvertTo-ProtocolDecimal $actual.evaluatedValue) -ne $jump.BV -or
                $actual.bonusApplied -ne $jump.Bonus -or $actual.repPenaltyApplied -ne $jump.Code.EndsWith('+REP')){
            throw "Scoring mismatch in program $($programs+1), row $($jump.Position), $($jump.Code)."
        }
    }
    $programs++
}
[pscustomobject]@{
    protocol="$event, $($protocol.id)"
    ruleProfileId=$profileId
    rows=$rows;uniqueCodes=$cache.Count;givenBonusRows=$bonusRows;matched=$correct
    scoredPrograms=$programs;scoredRows=$jumps.Count;scoredBonusRows=@($jumps | Where-Object Bonus).Count
}
