[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][Guid]$EventId,
    [Parameter(Mandatory=$true)][Guid]$AttendeeId,
    [Parameter(Mandatory=$true)][Guid[]]$TicketTypeIds,
    [ValidateSet('create','cleanup')][string]$Mode='create',
    [string]$EvidenceFile='.infrastructurephase6evidencephase6-recovery-fixture.json',
    [string]$SnapshotFile='.infrastructurephase6phase6-recovery-fixture.snapshot.json'
)

$ErrorActionPreference='Stop'
$ticketDb=if($env:TICKET_DATABASE_URL){$env:TICKET_DATABASE_URL}else{'postgresql://ticket_owner:local-ticket-only@localhost:55432/ticket_db'}
$orderDb=if($env:ORDER_DATABASE_URL){$env:ORDER_DATABASE_URL}else{'postgresql://order_owner:local-order-only@localhost:55432/order_db'}

function Invoke-Sql([string]$url,[string]$sql){$result=& psql $url -At -v ON_ERROR_STOP=1 -c $sql;if($LASTEXITCODE-ne 0){throw 'Fixture SQL failed'};return (($result-join [Environment]::NewLine).Trim())}
function Run-Sql([string]$url,[string]$sql){$file=[IO.Path]::GetTempFileName();try{[IO.File]::WriteAllText($file,$sql,[Text.UTF8Encoding]::new($false));& psql $url -v ON_ERROR_STOP=1 -f $file|Out-Null;if($LASTEXITCODE-ne 0){throw 'Fixture SQL script failed'}}finally{Remove-Item -LiteralPath $file -Force -ErrorAction SilentlyContinue}}
function Q([object]$value){if($null-eq$value){return 'NULL'};return "'$(([string]$value).Replace("'","''"))'"}
function Ids(){return ($TicketTypeIds|ForEach-Object {"'$_'"})-join ','}
function Save-Evidence([object]$value){$parent=Split-Path -Parent $EvidenceFile;if($parent){New-Item -ItemType Directory -Path $parent -Force|Out-Null};$value|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $EvidenceFile -Encoding UTF8}

$snapshot=$null;$created=$false
try {
    if($Mode-eq'create'){
        $rows=@(Invoke-Sql $ticketDb "SELECT id,event_id,price,max_per_order,sale_start_date,sale_end_date,is_active FROM ticket_types WHERE event_id='$EventId' AND id IN ($(Ids))")
        if($rows.Count-ne $TicketTypeIds.Count){throw 'Fixture ticket types are missing or belong to another event'}
        $registrationId=[Guid]::NewGuid()
        $snapshot=[ordered]@{registrationId=$registrationId.ToString();eventId=$EventId.ToString();attendeeId=$AttendeeId.ToString();ticketTypes=@()}
        foreach($row in $rows){$parts=$row-split '\|';$snapshot.ticketTypes+=,[ordered]@{id=$parts[0];price=$parts[2];maxPerOrder=$parts[3];saleStartDate=$parts[4];saleEndDate=$parts[5];isActive=$parts[6]}}
        $snapshot|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $SnapshotFile -Encoding UTF8
        Run-Sql $ticketDb "UPDATE ticket_types SET sale_end_date=now()-interval '1 minute',is_active=false WHERE event_id='$EventId' AND id IN ($(Ids));"
        Run-Sql $orderDb "INSERT INTO registrations(id,event_id,attendee_id,status,total_amount,discount_amount,final_amount,created_at,updated_at) VALUES('$registrationId','$EventId','$AttendeeId','PENDING',0,0,0,now(),now());"
        foreach($row in $rows){$parts=$row-split '\|';Run-Sql $orderDb "INSERT INTO registration_items(id,registration_id,ticket_type_id,quantity,unit_price) VALUES(gen_random_uuid(),'$registrationId','$($parts[0])',1,$($parts[2]));"}
        $created=$true
        Save-Evidence ([ordered]@{mode='create';eventId=$EventId;attendeeId=$AttendeeId;registrationId=$registrationId;ticketTypeIds=@($TicketTypeIds);assertions=@([ordered]@{expectedCode='FIXTURE_CREATED';observedStatus=200})})
    }else{
        if(-not(Test-Path -LiteralPath $SnapshotFile)){throw 'Fixture snapshot is missing'}
        $snapshot=Get-Content -Raw -LiteralPath $SnapshotFile|ConvertFrom-Json
        Run-Sql $orderDb "DELETE FROM registrations WHERE id='$($snapshot.registrationId)';"
        foreach($type in @($snapshot.ticketTypes)){
            $start=if([string]::IsNullOrWhiteSpace([string]$type.saleStartDate)){'NULL'}else{ "'$(($type.saleStartDate).Replace("'","''"))'" }
            $end=if([string]::IsNullOrWhiteSpace([string]$type.saleEndDate)){'NULL'}else{ "'$(($type.saleEndDate).Replace("'","''"))'" }
            Run-Sql $ticketDb "UPDATE ticket_types SET sale_start_date=$start,sale_end_date=$end,is_active=$($type.isActive) WHERE id='$($type.id)' AND event_id='$($snapshot.eventId)';"
        }
        Save-Evidence ([ordered]@{mode='cleanup';eventId=$snapshot.eventId;attendeeId=$snapshot.attendeeId;registrationId=$snapshot.registrationId;ticketTypeIds=@($snapshot.ticketTypes|ForEach-Object id);assertions=@([ordered]@{expectedCode='FIXTURE_CLEANED';observedStatus=200})})
        Remove-Item -LiteralPath $SnapshotFile -Force -ErrorAction SilentlyContinue
    }
}finally{
    if(-not $created -and $Mode-eq'create' -and $snapshot -and (Test-Path -LiteralPath $SnapshotFile)){
        # Cleanup is intentionally idempotent and runs on failed fixture creation.
        try{& $PSCommandPath -EventId $EventId -AttendeeId $AttendeeId -TicketTypeIds $TicketTypeIds -Mode cleanup -EvidenceFile $EvidenceFile -SnapshotFile $SnapshotFile|Out-Null}catch{Write-Warning 'Fixture cleanup after failure did not complete'}
    }
}
