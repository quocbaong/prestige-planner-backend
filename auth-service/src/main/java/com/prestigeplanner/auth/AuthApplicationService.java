package com.prestigeplanner.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@Service
class AuthApplicationService {
    private static final Duration OTP_TTL = Duration.ofMinutes(5);
    private final AuthRepository repository; private final PasswordEncoder passwords; private final JwtKeyService jwt;
    private final StringRedisTemplate redis; private final JavaMailSender mail; private final ObjectMapper json;
    private final RestClient users; private final long refreshSeconds; private final String from;
    private final SecureRandom random = new SecureRandom();

    AuthApplicationService(AuthRepository repository, PasswordEncoder passwords, JwtKeyService jwt,
            StringRedisTemplate redis, JavaMailSender mail, ObjectMapper json,
            @Value("${prestigeplanner.auth.user-service-url}") String userServiceUrl,
            @Value("${prestigeplanner.auth.refresh-token-seconds}") long refreshSeconds,
            @Value("${prestigeplanner.auth.email-from}") String from) {
        this.repository=repository; this.passwords=passwords; this.jwt=jwt; this.redis=redis; this.mail=mail;
        this.json=json; this.users=RestClient.builder().baseUrl(userServiceUrl).build(); this.refreshSeconds=refreshSeconds; this.from=from;
    }

    @Transactional
    void register(RegisterRequest request) {
        if (repository.existsEmail(request.email())) throw new ResponseStatusException(HttpStatus.CONFLICT,"Email already exists");
        String role = request.role()==null ? "ATTENDEE" : request.role().toUpperCase();
        if (!java.util.Set.of("ADMIN","ORGANIZER","ATTENDEE").contains(role)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid role");
        UUID userId=UUID.randomUUID(); Credential credential=new Credential(userId,request.email(),passwords.encode(request.password()),role,false,true);
        repository.insert(credential);
        UUID eventId=UUID.randomUUID();
        repository.outbox(eventId,"UserRegistered",userId,toJson(envelope(eventId,"UserRegistered",userId,Map.of(
                "userId",userId,"email",request.email(),"role",role,"fullName",request.fullName(),
                "companyName",request.companyName()==null?"":request.companyName(),"isVerified",false))));
        issueOtp("otp:",request.email(),"Xác thực tài khoản Prestige Planner");
    }

    AuthResponse login(LoginRequest request) {
        Credential c=repository.byEmail(request.email()).orElse(null);
        boolean ok=c!=null && c.active() && passwords.matches(request.password(),c.passwordHash());
        repository.audit(request.email(),c==null?null:c.userId(),ok);
        if (!ok) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Bad credentials");
        return tokens(c);
    }

    @Transactional AuthResponse refresh(String raw) {
        String hash=hash(raw); UUID userId=repository.validSession(hash,raw)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid refresh token"));
        Credential c=repository.byId(userId).filter(Credential::active)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid refresh token"));
        repository.revokeToken(hash,raw); return tokens(c);
    }

    @Transactional void logout(UUID userId) { if(userId!=null) repository.revokeUser(userId); }

    @Transactional void verifyOtp(VerifyOtpRequest request) {
        requireOtp("otp:",request.email(),request.otp()); Credential c=repository.byEmail(request.email())
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"User not found"));
        repository.verified(request.email()); UUID id=UUID.randomUUID();
        repository.outbox(id,"UserVerificationChanged",c.userId(),toJson(envelope(id,"UserVerificationChanged",c.userId(),Map.of("userId",c.userId(),"isVerified",true))));
        redis.delete("otp:"+request.email());
    }
    void resendOtp(String email) { Credential c=repository.byEmail(email).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"User not found")); if(c.verified()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Account already verified"); issueOtp("otp:",email,"Gửi lại mã xác thực Prestige Planner"); }
    void forgotPassword(String email) { repository.byEmail(email).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Account does not exist")); issueOtp("reset_otp:",email,"Yêu cầu khôi phục mật khẩu Prestige Planner"); }
    void verifyResetOtp(VerifyOtpRequest request) { requireOtp("reset_otp:",request.email(),request.otp()); }
    @Transactional void resetPassword(ResetPasswordRequest request) {
        requireOtp("reset_otp:",request.email(),request.otp()); Credential c=repository.byEmail(request.email()).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Account does not exist"));
        repository.password(c.userId(),passwords.encode(request.newPassword())); repository.revokeUser(c.userId()); redis.delete("reset_otp:"+request.email());
    }

    private AuthResponse tokens(Credential c) {
        byte[] bytes=new byte[32]; random.nextBytes(bytes); String refresh=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        repository.session(UUID.randomUUID(),c.userId(),hash(refresh),Instant.now().plusSeconds(refreshSeconds));
        UserResponse profile=loadProfile(c);
        if(!profile.isVerified().equals(c.verified())) profile=new UserResponse(profile.id(),profile.email(),profile.fullName(),profile.role(),c.verified(),profile.phone(),profile.website(),profile.address());
        return new AuthResponse(jwt.accessToken(c,profile.fullName()),refresh,profile);
    }
    private UserResponse loadProfile(Credential credential) {
        Exception last=null;
        for(int attempt=0;attempt<30;attempt++) {
            try {
                UserResponse profile=users.get().uri("/internal/users/{id}",credential.userId()).retrieve().body(UserResponse.class);
                if(profile!=null)return profile;
            } catch(Exception error) { last=error; }
            try { Thread.sleep(100); }
            catch(InterruptedException interrupted) { Thread.currentThread().interrupt();break; }
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"User profile is not synchronized yet",last);
    }
    private void issueOtp(String prefix,String email,String subject) {
        String otp=String.format("%06d",random.nextInt(1_000_000)); redis.opsForValue().set(prefix+email,otp,OTP_TTL);
        SimpleMailMessage message=new SimpleMailMessage(); message.setFrom(from); message.setTo(email); message.setSubject(subject); message.setText("Mã OTP của bạn là " + otp + ". Mã có hiệu lực trong 5 phút."); mail.send(message);
    }
    private void requireOtp(String prefix,String email,String otp) { if(!otp.equals(redis.opsForValue().get(prefix+email))) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Mã OTP không chính xác hoặc đã hết hạn"); }
    private String hash(String value) { try { return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch(Exception e){throw new IllegalStateException(e);} }
    private String toJson(Object value) { try{return json.writeValueAsString(value);}catch(JsonProcessingException e){throw new IllegalStateException(e);} }
    private Map<String,Object> envelope(UUID eventId,String type,UUID aggregateId,Object payload){return Map.of("eventId",eventId,"eventType",type,"schemaVersion","v1","occurredAt",Instant.now().toString(),"producer","auth-service","correlationId",eventId.toString(),"aggregateId",aggregateId,"payload",payload);}
}
