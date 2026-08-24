package com.prestigeplanner.event;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/v1/internal/events")
class EventInternalController {
    private final EventRepository repository;
    private final byte[] expectedToken;

    EventInternalController(EventRepository repository,
                            @Value("${prestigeplanner.event.compatibility-token}") String expectedToken) {
        this.repository = repository;
        this.expectedToken = expectedToken.getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping("/{eventId}/ownership")
    EventDtos.OwnershipSnapshot ownership(@PathVariable UUID eventId,
                                          @RequestHeader("X-Service-Token") String token) {
        if (token == null || !MessageDigest.isEqual(expectedToken, token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid service credential");
        }
        Map<String,Object> e=repository.byId(eventId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND,"Event not found with id: "+eventId));
        EventDtos.OwnershipSnapshot x=new EventDtos.OwnershipSnapshot();
        x.eventId=eventId;x.organizerId=(UUID)e.get("organizer_id");x.title=text(e,"title");x.slug=text(e,"slug");
        x.description=text(e,"description");x.shortDesc=text(e,"short_desc");x.category=text(e,"category");x.status=text(e,"status");
        x.venue=text(e,"venue");x.address=text(e,"address");x.city=text(e,"city");x.timezone=text(e,"timezone");
        x.latitude=number(e,"latitude");x.longitude=number(e,"longitude");x.startDate=instant(e,"start_date");x.endDate=instant(e,"end_date");
        x.registrationDeadline=instant(e,"registration_deadline");x.publishedAt=instant(e,"published_at");
        x.maxAttendees=integer(e,"max_attendees");x.currentAttendees=integer(e,"current_attendees");
        x.isApproved=bool(e,"is_approved");x.isPendingApproval=bool(e,"is_pending_approval");x.isSalesActive=bool(e,"is_sales_active");x.isFeatured=bool(e,"is_featured");
        x.tags=tags(e.get("tags"));
        return x;
    }

    private static String text(Map<String,Object> m,String key){Object v=m.get(key);return v==null?null:String.valueOf(v);}
    private static Boolean bool(Map<String,Object> m,String key){Object v=m.get(key);return v instanceof Boolean b?b:Boolean.valueOf(String.valueOf(v));}
    private static Integer integer(Map<String,Object> m,String key){Object v=m.get(key);return v instanceof Number n?n.intValue():null;}
    private static Double number(Map<String,Object> m,String key){Object v=m.get(key);return v instanceof Number n?n.doubleValue():null;}
    private static Instant instant(Map<String,Object> m,String key){Object v=m.get(key);return v instanceof Timestamp t?t.toInstant():v instanceof Instant i?i:null;}
    private static List<String> tags(Object v){if(v instanceof String[] a)return Arrays.asList(a);if(v instanceof java.sql.Array a)try{return Arrays.asList((String[])a.getArray());}catch(Exception ignored){}return List.of();}
}
