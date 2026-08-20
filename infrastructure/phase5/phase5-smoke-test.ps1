param(
 [string]$Gateway='http://localhost:8080',
 [Parameter(Mandatory=$true)][string]$OrganizerToken,
 [Parameter(Mandatory=$true)][string]$AdminToken
)
$ErrorActionPreference='Stop'
function Call([string]$method,[string]$path,[string]$token,$body=$null){$headers=@{Authorization="Bearer $token";'X-Correlation-Id'=[guid]::NewGuid().ToString()};$args=@{Method=$method;Uri="$Gateway$path";Headers=$headers;ContentType='application/json'};if($null-ne$body){$args.Body=($body|ConvertTo-Json -Depth 8)};Invoke-RestMethod @args}
$start=(Get-Date).ToUniversalTime().AddDays(7);$finish=$start.AddHours(2)
$event=Call POST '/api/v1/organizer/events' $OrganizerToken @{title="Phase 5 smoke $([guid]::NewGuid().ToString('N').Substring(0,8))";description='cutover verification';category='TECH';venue='Smoke Venue';address='Smoke Address';city='Bangkok';startDate=$start.ToString('o');endDate=$finish.ToString('o');timezone='Asia/Bangkok'}
if(-not$event.id-or-not$event.slug){throw 'Create did not preserve UUID/slug contract'}
Call PATCH "/api/v1/organizer/events/$($event.id)/submit-approval" $OrganizerToken|Out-Null
Call POST "/api/v1/admin/events/$($event.id)/approve" $AdminToken|Out-Null
$published=Call PATCH "/api/v1/organizer/events/$($event.id)/publish" $OrganizerToken @{}
if($published.status-ne'PUBLISHED'-or-not$published.ticketTypes){throw 'Publish/default-ticket compatibility failed'}
Call PATCH "/api/v1/organizer/events/$($event.id)/toggle-sales" $OrganizerToken|Out-Null
$public=Call GET "/api/v1/events/$($event.slug)" $OrganizerToken
$metrics=Call GET "/api/v1/organizer/events/$($event.id)/metrics" $OrganizerToken
if($public.id-ne$event.id-or$metrics.eventId-ne$event.id){throw 'Public detail or Event-owned metrics contract failed'}
Write-Output "PASS: Phase 5 Gateway cutover smoke event=$($event.id) slug=$($event.slug)"
