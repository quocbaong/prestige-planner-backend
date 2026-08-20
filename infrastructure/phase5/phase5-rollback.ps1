param([Parameter(Mandatory=$true)][datetime]$DeltaFrom,[switch]$ConfirmReverseSync)
$ErrorActionPreference='Stop'
if(-not $ConfirmReverseSync){throw 'ConfirmReverseSync is required after both writers have been frozen'}
$legacy=if($env:LEGACY_DATABASE_URL){$env:LEGACY_DATABASE_URL}else{'postgresql://legacy_owner:local-legacy-only@localhost:55432/legacydb'}
$event=if($env:EVENT_DATABASE_URL){$env:EVENT_DATABASE_URL}else{'postgresql://event_owner:local-event-only@localhost:55432/event_db'}
$specs=@(
 @('events','id,organizer_id,title,slug,description,short_desc,category,status,is_approved,is_pending_approval,is_sales_active,banner_url,thumbnail_url,venue,address,city,latitude,longitude,timezone,start_date,end_date,registration_deadline,max_attendees,current_attendees,is_featured,tags,published_at,created_at,updated_at'),
 @('venues','id,organizer_id,name,address,city,capacity,image_url,created_at,updated_at'),
 @('event_schedules','id,event_id,title,description,start_time,end_time,location,speaker,icon,sort_order,created_at,updated_at'),
 @('event_timelines','id,event_id,title,description,due_date,status,assignee,priority,progress,sort_order,created_at,updated_at'),
 @('invitations','id,event_id,invited_by,email,token,status,sent_at,responded_at,created_at,updated_at'),
 @('event_templates','id,organizer_id,name,description,category,venue,address,city,banner_url,tags,ticket_types_json,schedules_json,timelines_json,created_at,updated_at'),
 @('reviews','id,event_id,user_id,rating,comment,is_public,created_at,updated_at')
)
$utc=$DeltaFrom.ToUniversalTime().ToString('yyyy-MM-dd HH:mm:ss.fffffff+00')
foreach($spec in $specs){
 $table=$spec[0];$columns=$spec[1];$csv=[IO.Path]::GetTempFileName();$sqlFile=[IO.Path]::GetTempFileName()
 try{
  & psql $event -v ON_ERROR_STOP=1 -c "\copy (select $columns from $table where updated_at >= '$utc'::timestamptz) TO '$($csv.Replace("'","''"))' WITH (FORMAT csv)"|Out-Null;if($LASTEXITCODE){throw "export failed: $table"}
  $updates=($columns.Split(',')|Where-Object{$_ -ne 'id'}|ForEach-Object{"$_=excluded.$_"})-join ','
  $script="CREATE TEMP TABLE phase5_reverse (LIKE $table INCLUDING DEFAULTS);`n\copy phase5_reverse($columns) FROM '$($csv.Replace("'","''"))' WITH (FORMAT csv)`nINSERT INTO $table($columns) SELECT $columns FROM phase5_reverse ON CONFLICT(id) DO UPDATE SET $updates;"
  [IO.File]::WriteAllText($sqlFile,$script,[Text.UTF8Encoding]::new($false));& psql $legacy -v ON_ERROR_STOP=1 -f $sqlFile|Out-Null;if($LASTEXITCODE){throw "reverse import failed: $table"}
 }finally{Remove-Item -LiteralPath $csv,$sqlFile -Force -ErrorAction SilentlyContinue}
}
for($i=$specs.Count-1;$i-ge 0;$i--){
 $table=$specs[$i][0];$csv=[IO.Path]::GetTempFileName();$sqlFile=[IO.Path]::GetTempFileName()
 try{
  & psql $event -v ON_ERROR_STOP=1 -c "\copy (select id from $table) TO '$($csv.Replace("'","''"))' WITH (FORMAT csv)"|Out-Null;if($LASTEXITCODE){throw "authoritative id export failed: $table"}
  $script="CREATE TEMP TABLE phase5_reverse_ids(id uuid primary key);`n\copy phase5_reverse_ids(id) FROM '$($csv.Replace("'","''"))' WITH (FORMAT csv)`nDELETE FROM $table d WHERE NOT EXISTS (SELECT 1 FROM phase5_reverse_ids s WHERE s.id=d.id);"
  [IO.File]::WriteAllText($sqlFile,$script,[Text.UTF8Encoding]::new($false));& psql $legacy -v ON_ERROR_STOP=1 -f $sqlFile|Out-Null;if($LASTEXITCODE){throw "reverse deletion reconciliation failed: $table"}
 }finally{Remove-Item -LiteralPath $csv,$sqlFile -Force -ErrorAction SilentlyContinue}
}
Write-Output 'PASS: reverse delta applied. Run phase5-backfill.ps1 -Mode verify before disabling Event routes and restoring the legacy writer.'
