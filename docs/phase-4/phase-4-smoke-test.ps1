param(
  [string]$BaseUrl = 'http://localhost:8080/api/v1',
  [int]$PostgresPort = 55432,
  [string]$AdminEmail = 'admin@prestigeplanner.com',
  [string]$OrganizerEmail = 'organizer@test.com',
  [string]$AttendeeEmail = 'attendee@test.com',
  [string]$Password = 'password123',
  [string]$LegacySecret = 'your_super_secret_key_at_least_32_characters_long'
)
$ErrorActionPreference = 'Stop'

function Invoke-Api($Method,$Path,$Body,$Token) {
  $headers=@{'X-Correlation-ID'=[guid]::NewGuid().ToString()}
  if($Token){$headers.Authorization="Bearer $Token"}
  $params=@{Method=$Method;Uri="$BaseUrl$Path";Headers=$headers;UseBasicParsing=$true}
  if($null-ne$Body){$params.ContentType='application/json; charset=utf-8';$params.Body=[Text.Encoding]::UTF8.GetBytes(($Body|ConvertTo-Json -Depth 10))}
  Invoke-WebRequest @params
}
function Expect-Status($Expected,$Method,$Path,$Body,$Token){
  try{$response=Invoke-Api $Method $Path $Body $Token;$actual=[int]$response.StatusCode}
  catch{if($null-eq$_.Exception.Response){throw};$actual=[int]$_.Exception.Response.StatusCode}
  if($actual-ne$Expected){throw "$Method $Path expected $Expected but got $actual"}
}
function Login($Email,$LoginPassword=$Password){
  ((Invoke-Api POST '/auth/login' @{email=$Email;password=$LoginPassword} $null).Content|ConvertFrom-Json)
}
function Decode-Part($Value){$padded=$Value.Replace('-','+').Replace('_','/');while($padded.Length%4-ne 0){$padded+='='};[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($padded))|ConvertFrom-Json}
function B64Url([byte[]]$Bytes){[Convert]::ToBase64String($Bytes).TrimEnd('=').Replace('+','-').Replace('/','_')}
function Legacy-Token($Email){$now=[DateTimeOffset]::UtcNow.ToUnixTimeSeconds();$header=B64Url([Text.Encoding]::UTF8.GetBytes('{"alg":"HS256","typ":"JWT"}'));$payload=B64Url([Text.Encoding]::UTF8.GetBytes((@{sub=$Email;role='ORGANIZER';iat=$now;exp=$now+300}|ConvertTo-Json -Compress)));$hmac=[Security.Cryptography.HMACSHA256]::new([Text.Encoding]::UTF8.GetBytes($LegacySecret));"$header.$payload.$(B64Url($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes("$header.$payload"))))"}
function Sql($Database,$User,$PasswordValue,$Query){$env:PGPASSWORD=$PasswordValue;$result=& 'C:\Program Files\PostgreSQL\18\bin\psql.exe' -h 127.0.0.1 -p $PostgresPort -U $User -d $Database -At -v ON_ERROR_STOP=1 -c $Query;if($LASTEXITCODE-ne 0){throw "psql failed for $Database"};$result}
function Redis-Get($Key){(docker exec -e REDISCLI_AUTH=local-redis-only prestige-planner-phase4-redis-1 redis-cli --raw GET $Key 2>$null).Trim()}

Write-Output 'CHECK: three-role login, RS256/JWKS and routed RBAC'
$admin=Login $AdminEmail;$organizer=Login $OrganizerEmail;$attendee=Login $AttendeeEmail
if($admin.user.role-ne'ADMIN'-or$organizer.user.role-ne'ORGANIZER'-or$attendee.user.role-ne'ATTENDEE'){throw 'Role mismatch in login response'}
$header=Decode-Part ($organizer.accessToken.Split('.')[0]);if($header.alg-ne'RS256'-or[string]::IsNullOrWhiteSpace($header.kid)){throw 'Access token is not RS256 with kid'}
Invoke-Api GET '/organizer/events' $null $organizer.accessToken|Out-Null
Invoke-Api GET '/attendee/registrations' $null $attendee.accessToken|Out-Null
$feedback=(Invoke-Api GET '/admin/feedback' $null $admin.accessToken).Content|ConvertFrom-Json
if($feedback.items.Count-lt 1-or$feedback.trendsThisMonth.Count-ne 6-or$feedback.logs.Count-lt 2){throw 'Feedback response no longer preserves the existing UX contract'}
Expect-Status 403 GET '/admin/feedback' $null $organizer.accessToken
Expect-Status 403 GET '/admin/feedback' $null $attendee.accessToken
Expect-Status 401 PUT '/users/profile' @{fullName='No Auth'} $null
Invoke-Api PUT '/users/profile' @{fullName='Phase 4 Attendee';phone='0900000000';address='Ha Noi'} $attendee.accessToken|Out-Null
$feedbackId=$feedback.items[0].id
Invoke-Api POST '/admin/feedback/action' @{feedbackId=$feedbackId;actionType='REPLY';replyText='Phase 4 verified'} $admin.accessToken|Out-Null
$feedbackStatus=Sql 'user_db' 'user_owner' 'local-user-only' "select status||'|'||coalesce(admin_reply,'') from feedbacks where id='$feedbackId'"
if($feedbackStatus-ne'RESOLVED|Phase 4 verified'){throw 'Feedback action was not persisted by User Service'}

Write-Output 'CHECK: refresh rotation and logout revocation'
$rotated=(Invoke-Api POST '/auth/refresh' @{refreshToken=$attendee.refreshToken} $null).Content|ConvertFrom-Json
Expect-Status 401 POST '/auth/refresh' @{refreshToken=$attendee.refreshToken} $null
Invoke-Api POST '/auth/logout' $null $rotated.accessToken|Out-Null
Expect-Status 401 POST '/auth/refresh' @{refreshToken=$rotated.refreshToken} $null

Write-Output 'CHECK: legacy HMAC coexistence'
$legacy=Legacy-Token $OrganizerEmail
Invoke-Api GET '/organizer/events' $null $legacy|Out-Null

Write-Output 'CHECK: register, duplicate, resend/verify OTP and profile synchronization'
$email="phase4.smoke.$([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds())@example.test"
Invoke-Api POST '/auth/register' @{fullName='Phase Four Smoke';email=$email;password=$Password;role='ATTENDEE'} $null|Out-Null
Expect-Status 409 POST '/auth/register' @{fullName='Duplicate';email=$email;password=$Password;role='ATTENDEE'} $null
$otp=Redis-Get "otp:$email";if($otp-notmatch'^\d{6}$'){throw 'Registration OTP was not persisted in Redis'}
Invoke-Api POST "/auth/resend-otp?email=$([uri]::EscapeDataString($email))" $null $null|Out-Null
$otp=Redis-Get "otp:$email";if($otp-notmatch'^\d{6}$'){throw 'Resent OTP was not persisted in Redis'}
Invoke-Api POST '/auth/verify-otp' @{email=$email;otp=$otp} $null|Out-Null
$newUser=Login $email
if(-not$newUser.user.isVerified-or[string]::IsNullOrWhiteSpace($newUser.user.fullName)){throw 'Verified login returned an incomplete synchronized profile'}

Write-Output 'CHECK: forgot/verify-reset/reset password and session revocation'
Invoke-Api POST "/auth/forgot-password?email=$([uri]::EscapeDataString($email))" $null $null|Out-Null
$resetOtp=Redis-Get "reset_otp:$email";if($resetOtp-notmatch'^\d{6}$'){throw 'Reset OTP was not persisted in Redis'}
Invoke-Api POST '/auth/verify-reset-otp' @{email=$email;otp=$resetOtp} $null|Out-Null
$newPassword="$Password!"
Invoke-Api POST '/auth/reset-password' @{email=$email;otp=$resetOtp;newPassword=$newPassword} $null|Out-Null
Expect-Status 401 POST '/auth/login' @{email=$email;password=$Password} $null
$resetLogin=Login $email $newPassword
if($resetLogin.user.email-ne$email){throw 'Login with the reset password failed'}
Expect-Status 401 POST '/auth/refresh' @{refreshToken=$newUser.refreshToken} $null

Write-Output 'CHECK: UUID reconciliation, Outbox/Inbox and duplicate Kafka delivery'
$profileId=Sql 'user_db' 'user_owner' 'local-user-only' "select user_id from user_profiles where email='$email'"
$authId=Sql 'auth_db' 'auth_owner' 'local-auth-only' "select user_id from auth_credentials where email='$email'"
if(-not$profileId-or$authId-ne$profileId){throw 'userId mismatch between auth_db and user_db'}
$deadline=(Get-Date).AddSeconds(15);do{$pending=Sql 'auth_db' 'auth_owner' 'local-auth-only' 'select count(*) from auth_outbox where published_at is null';if([int]$pending-eq 0){break};Start-Sleep -Milliseconds 500}while((Get-Date)-lt$deadline)
if([int]$pending-ne 0){throw "Auth Outbox still has $pending unpublished events"}
$eventId=Sql 'auth_db' 'auth_owner' 'local-auth-only' "select event_id from auth_outbox where aggregate_id='$authId' and event_type='UserRegistered' order by occurred_at limit 1"
$eventPayload=Sql 'auth_db' 'auth_owner' 'local-auth-only' "select payload::text from auth_outbox where event_id='$eventId'"
1..2|ForEach-Object{$eventPayload|docker exec -i prestige-planner-phase4-kafka-1 /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server kafka:9092 --topic prestige-planner.identity.user.events.v1;if($LASTEXITCODE-ne 0){throw 'Duplicate Kafka publish failed'}}
Start-Sleep -Seconds 3
$inboxCount=Sql 'user_db' 'user_owner' 'local-user-only' "select count(*) from user_inbox where event_id='$eventId'"
$profileCount=Sql 'user_db' 'user_owner' 'local-user-only' "select count(*) from user_profiles where user_id='$profileId'"
if([int]$inboxCount-ne 1-or[int]$profileCount-ne 1){throw 'Duplicate UserRegistered created duplicate Inbox/profile state'}

Write-Output 'PASS: complete Phase 4 Auth/User/Feedback/JWT/rollback-compatibility/Outbox-Inbox acceptance flow.'