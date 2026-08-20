param(
  [ValidateSet('snapshot','delta','verify')][string]$Mode='verify',
  [datetime]$DeltaFrom,
  [switch]$ReplaceDestination
)
$ErrorActionPreference='Stop'
$legacy=if($env:LEGACY_DATABASE_URL){$env:LEGACY_DATABASE_URL}else{'postgresql://legacy_owner:local-legacy-only@localhost:55432/legacydb'}
$event=if($env:EVENT_DATABASE_URL){$env:EVENT_DATABASE_URL}else{'postgresql://event_owner:local-event-only@localhost:55432/event_db'}

$specs=@(
  [pscustomobject]@{table='events';columns='id,organizer_id,title,slug,description,short_desc,category,status,is_approved,is_pending_approval,is_sales_active,banner_url,thumbnail_url,venue,address,city,latitude,longitude,timezone,start_date,end_date,registration_deadline,max_attendees,current_attendees,is_featured,tags,published_at,created_at,updated_at';source='select id,organizer_id,title,slug,description,short_desc,category,status,is_approved,is_pending_approval,is_sales_active,banner_url,thumbnail_url,venue,address,city,latitude,longitude,timezone,start_date,end_date,registration_deadline,max_attendees,current_attendees,is_featured,tags,published_at,created_at,updated_at from events'},
  [pscustomobject]@{table='event_ticket_type_projection';columns='id,event_id,name,description,price,total_quantity,sold_quantity,max_per_order,is_active,source_event_id,updated_at';source='select id,event_id,name,description,price,total_quantity,sold_quantity,max_per_order,is_active,event_id as source_event_id,updated_at from ticket_types'},
  [pscustomobject]@{table='venues';columns='id,organizer_id,name,address,city,capacity,image_url,created_at,updated_at';source='select id,organizer_id,name,address,city,capacity,image_url,created_at,updated_at from venues'},
  [pscustomobject]@{table='event_schedules';columns='id,event_id,title,description,start_time,end_time,location,speaker,icon,sort_order,created_at,updated_at';source='select id,event_id,title,description,start_time,end_time,location,speaker,icon,sort_order,created_at,updated_at from event_schedules'},
  [pscustomobject]@{table='event_timelines';columns='id,event_id,title,description,due_date,status,assignee,priority,progress,sort_order,created_at,updated_at';source='select id,event_id,title,description,due_date,status,assignee,priority,progress,sort_order,created_at,updated_at from event_timelines'},
  [pscustomobject]@{table='invitations';columns='id,event_id,invited_by,email,token,status,sent_at,responded_at,created_at,updated_at';source='select id,event_id,invited_by,email,token,status,sent_at,responded_at,created_at,updated_at from invitations'},
  [pscustomobject]@{table='event_templates';columns='id,organizer_id,name,description,category,venue,address,city,banner_url,tags,ticket_types_json,schedules_json,timelines_json,created_at,updated_at';source='select id,organizer_id,name,description,category,venue,address,city,banner_url,tags,ticket_types_json,schedules_json,timelines_json,created_at,updated_at from event_templates'},
  [pscustomobject]@{table='reviews';columns='id,event_id,user_id,rating,comment,is_public,created_at,updated_at';source='select id,event_id,user_id,rating,comment,is_public,created_at,updated_at from reviews'}
)

function Invoke-PsqlScalar([string]$url,[string]$sql){$v=& psql $url -v ON_ERROR_STOP=1 -At -F '|' -c $sql;if($LASTEXITCODE){throw "psql failed: $sql"};return $v}
function Invoke-SqlFile([string]$url,[string]$content){$f=[IO.Path]::GetTempFileName();try{[IO.File]::WriteAllText($f,$content,[Text.UTF8Encoding]::new($false));& psql $url -v ON_ERROR_STOP=1 -f $f|Out-Null;if($LASTEXITCODE){throw 'psql script failed'}}finally{Remove-Item -LiteralPath $f -Force -ErrorAction SilentlyContinue}}
function Sync([object]$spec,[string]$where){
  $csv=[IO.Path]::GetTempFileName();$sqlFile=[IO.Path]::GetTempFileName()
  try{
    $query=$spec.source+$where
    & psql $legacy -v ON_ERROR_STOP=1 -c "\copy ($query) TO '$($csv.Replace("'","''"))' WITH (FORMAT csv)"|Out-Null
    if($LASTEXITCODE){throw "source export failed: $($spec.table)"}
    $updates=($spec.columns.Split(',')|Where-Object{$_ -ne 'id'}|ForEach-Object{"$_=excluded.$_"}) -join ','
    $script="CREATE TEMP TABLE phase5_stage (LIKE $($spec.table) INCLUDING DEFAULTS);`n\copy phase5_stage($($spec.columns)) FROM '$($csv.Replace("'","''"))' WITH (FORMAT csv)`nINSERT INTO $($spec.table)($($spec.columns)) SELECT $($spec.columns) FROM phase5_stage ON CONFLICT(id) DO UPDATE SET $updates;"
    [IO.File]::WriteAllText($sqlFile,$script,[Text.UTF8Encoding]::new($false));& psql $event -v ON_ERROR_STOP=1 -f $sqlFile|Out-Null
    if($LASTEXITCODE){throw "destination import failed: $($spec.table)"}
  }finally{Remove-Item -LiteralPath $csv,$sqlFile -Force -ErrorAction SilentlyContinue}
}
function Reconcile-Deletions([object]$spec){
  $csv=[IO.Path]::GetTempFileName();$sqlFile=[IO.Path]::GetTempFileName()
  try{
    $query="select id from ($($spec.source)) phase5_source"
    & psql $legacy -v ON_ERROR_STOP=1 -c "\copy ($query) TO '$($csv.Replace("'","''"))' WITH (FORMAT csv)"|Out-Null
    if($LASTEXITCODE){throw "source id export failed: $($spec.table)"}
    $script="CREATE TEMP TABLE phase5_authoritative_ids(id uuid primary key);`n\copy phase5_authoritative_ids(id) FROM '$($csv.Replace("'","''"))' WITH (FORMAT csv)`nDELETE FROM $($spec.table) d WHERE NOT EXISTS (SELECT 1 FROM phase5_authoritative_ids s WHERE s.id=d.id);"
    [IO.File]::WriteAllText($sqlFile,$script,[Text.UTF8Encoding]::new($false));& psql $event -v ON_ERROR_STOP=1 -f $sqlFile|Out-Null
    if($LASTEXITCODE){throw "destination deletion reconciliation failed: $($spec.table)"}
  }finally{Remove-Item -LiteralPath $csv,$sqlFile -Force -ErrorAction SilentlyContinue}
}
function Canonical([string]$url,[string]$select){Invoke-PsqlScalar $url "select count(*)||'|'||encode(digest(coalesce(string_agg(row_to_json(x)::text,E'\\n' order by x.id),''),'sha256'),'hex') from ($select) x"}
function Check([object]$spec){
  $source=Canonical $legacy $spec.source;$targetSelect="select $($spec.columns) from $($spec.table)";$target=Canonical $event $targetSelect
  $s=$source.Split('|');$d=$target.Split('|');$status=if($s[0] -eq $d[0] -and $s[1] -eq $d[1]){'MATCH'}else{'MISMATCH'}
  Invoke-PsqlScalar $event "insert into migration_checkpoint(checkpoint_key,source_count,destination_count,source_checksum,destination_checksum,status) values('$($spec.table)',$($s[0]),$($d[0]),'$($s[1])','$($d[1])','$status') on conflict(checkpoint_key) do update set source_count=excluded.source_count,destination_count=excluded.destination_count,source_checksum=excluded.source_checksum,destination_checksum=excluded.destination_checksum,status=excluded.status,captured_at=now()"|Out-Null
  [pscustomobject]@{table=$spec.table;source=$s[0];destination=$d[0];status=$status}
}
function Sync-Settings{
  $rows=Invoke-PsqlScalar $legacy "select setting_key||'|'||coalesce(setting_value,'') from system_settings where setting_key like 'event.%' order by setting_key"
  foreach($row in $rows){$parts=$row.Split('|',2);$k=$parts[0].Replace("'","''");$v=$parts[1].Replace("'","''");Invoke-PsqlScalar $event "insert into event_settings(setting_key,setting_value,value_type) values('$k','$v','string') on conflict(setting_key) do update set setting_value=excluded.setting_value,updated_at=now()"|Out-Null}
}
function Check-Settings{
  $sourceSelect="select setting_key,coalesce(setting_value,'') as setting_value from system_settings where setting_key like 'event.%'"
  $src=Invoke-PsqlScalar $legacy "select count(*)||'|'||encode(digest(coalesce(string_agg(setting_key||'='||setting_value,E'\\n' order by setting_key),''),'sha256'),'hex') from ($sourceSelect) x"
  $keys=Invoke-PsqlScalar $legacy "select coalesce(string_agg(quote_literal(setting_key),',' order by setting_key),'NULL') from system_settings where setting_key like 'event.%'"
  $dst=Invoke-PsqlScalar $event "select count(*)||'|'||encode(digest(coalesce(string_agg(setting_key||'='||setting_value,E'\\n' order by setting_key),''),'sha256'),'hex') from event_settings where setting_key in ($keys)"
  $s=$src.Split('|');$d=$dst.Split('|');$status=if($s[0]-eq $d[0]-and$s[1]-eq$d[1]){'MATCH'}else{'MISMATCH'}
  Invoke-PsqlScalar $event "insert into migration_checkpoint(checkpoint_key,source_count,destination_count,source_checksum,destination_checksum,status) values('event_settings',$($s[0]),$($d[0]),'$($s[1])','$($d[1])','$status') on conflict(checkpoint_key) do update set source_count=excluded.source_count,destination_count=excluded.destination_count,source_checksum=excluded.source_checksum,destination_checksum=excluded.destination_checksum,status=excluded.status,captured_at=now()"|Out-Null
  [pscustomobject]@{table='event_settings';source=$s[0];destination=$d[0];status=$status}
}

if($Mode -eq 'snapshot'){
  if($ReplaceDestination){Invoke-PsqlScalar $event 'truncate table reviews,event_templates,invitations,event_timelines,event_schedules,venues,events cascade'|Out-Null}
  foreach($spec in $specs){Sync $spec ''}
  for($i=$specs.Count-1;$i-ge 0;$i--){Reconcile-Deletions $specs[$i]}
  Sync-Settings
}
if($Mode -eq 'delta'){
  if(-not $PSBoundParameters.ContainsKey('DeltaFrom')){throw 'DeltaFrom is required for a real delta sync'}
  $utc=$DeltaFrom.ToUniversalTime().ToString('yyyy-MM-dd HH:mm:ss.fffffff+00')
  foreach($spec in $specs){Sync $spec " where updated_at >= '$utc'::timestamptz"}
  for($i=$specs.Count-1;$i-ge 0;$i--){Reconcile-Deletions $specs[$i]}
  Sync-Settings
}
$results=@($specs|ForEach-Object{Check $_})+@(Check-Settings);$results|Format-Table -AutoSize
if($results.status -contains 'MISMATCH'){throw 'PHASE5_BACKFILL_MISMATCH'}
Write-Output "PASS: phase5 $Mode canonical checkpoint/count/checksum reconciliation"
