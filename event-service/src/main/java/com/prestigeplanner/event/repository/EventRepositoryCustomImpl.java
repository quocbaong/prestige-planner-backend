package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

public class EventRepositoryCustomImpl implements EventRepositoryCustom {
    private final JdbcTemplate db;

    public EventRepositoryCustomImpl(JdbcTemplate db) {
        this.db = db;
    }

    public List<Map<String, Object>> events(String owner, String path, EventFilterRequest f) {
        StringBuilder q = new StringBuilder("select * from events where 1=1 ");
        List<Object> a = new ArrayList<>();
        if (owner != null) {
            q.append("and organizer_id=? ");
            a.add(UUID.fromString(owner));
        }
        if (f != null) {
            if (f.getSearch() != null && !f.getSearch().isBlank()) {
                q.append("and (lower(title) like ? or lower(description) like ?) ");
                String v = "%" + f.getSearch().toLowerCase() + "%";
                a.add(v);
                a.add(v);
            }
            if (f.getCategory() != null) {
                q.append("and category=?::event_category ");
                a.add(f.getCategory());
            }
            if (f.getStatus() != null) {
                q.append("and status=?::event_status ");
                a.add(f.getStatus());
            }
            if (f.getCity() != null) {
                q.append("and lower(city)=lower(?) ");
                a.add(f.getCity());
            }
            if (f.getStartDateFrom() != null) {
                q.append("and start_date>=? ");
                a.add(Timestamp.from(f.getStartDateFrom()));
            }
            if (f.getStartDateTo() != null) {
                q.append("and start_date<=? ");
                a.add(Timestamp.from(f.getStartDateTo()));
            }
            if (f.getIsFeatured() != null) {
                q.append("and is_featured=? ");
                a.add(f.getIsFeatured());
            }
        }
        q.append("order by created_at desc");
        return db.queryForList(q.toString(), a.toArray());
    }

    public Optional<Map<String, Object>> byId(UUID id) {
        return one("select * from events where id=?", id);
    }

    public Optional<Map<String, Object>> publicById(UUID id) {
        return one("select * from events where id=? and status='PUBLISHED'::event_status", id);
    }

    public Optional<Map<String, Object>> byOwner(UUID id, UUID owner) {
        return one("select * from events where id=? and organizer_id=?", id, owner);
    }

    public Optional<Map<String, Object>> bySlug(String slug) {
        return one("select * from events where slug=? and status='PUBLISHED'::event_status", slug);
    }

    private Optional<Map<String, Object>> one(String q, Object... a) {
        List<Map<String, Object>> r = db.queryForList(q, a);
        return r.stream().findFirst();
    }

    public UUID insertEvent(UUID owner, CreateEventRequest r, String slug) {
        UUID id = UUID.randomUUID();
        db.update(
                "insert into"
                    + " events(id,organizer_id,title,slug,description,short_desc,category,venue,address,city,latitude,longitude,timezone,start_date,end_date,registration_deadline,max_attendees,tags,banner_url,thumbnail_url)"
                    + " values(?,?,?,?,?,?,?::event_category,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id,
                owner,
                r.getTitle(),
                slug,
                r.getDescription(),
                r.getShortDesc(),
                cat(r.getCategory()),
                r.getVenue(),
                r.getAddress(),
                r.getCity(),
                r.getLatitude(),
                r.getLongitude(),
                tz(r.getTimezone()),
                ts(r.getStartDate()),
                ts(r.getEndDate()),
                ts(r.getRegistrationDeadline()),
                r.getMaxAttendees(),
                arr(r.getTags()),
                r.getBannerUrl(),
                r.getThumbnailUrl());
        ensureMetric(id);
        return id;
    }

    public void updateEvent(UUID id, UpdateEventRequest r, String slug) {
        db.update(
                "update events set"
                    + " title=coalesce(?,title),slug=coalesce(?,slug),description=coalesce(?,description),short_desc=coalesce(?,short_desc),category=coalesce(?::event_category,category),venue=coalesce(?,venue),address=coalesce(?,address),city=coalesce(?,city),latitude=coalesce(?,latitude),longitude=coalesce(?,longitude),timezone=coalesce(?,timezone),start_date=coalesce(?,start_date),end_date=coalesce(?,end_date),registration_deadline=coalesce(?,registration_deadline),max_attendees=coalesce(?,max_attendees),tags=coalesce(?,tags),banner_url=coalesce(?,banner_url),thumbnail_url=coalesce(?,thumbnail_url),updated_at=now()"
                    + " where id=?",
                r.getTitle(),
                slug,
                r.getDescription(),
                r.getShortDesc(),
                catNullable(r.getCategory()),
                r.getVenue(),
                r.getAddress(),
                r.getCity(),
                r.getLatitude(),
                r.getLongitude(),
                r.getTimezone(),
                ts(r.getStartDate()),
                ts(r.getEndDate()),
                ts(r.getRegistrationDeadline()),
                r.getMaxAttendees(),
                arrNullable(r.getTags()),
                r.getBannerUrl(),
                r.getThumbnailUrl(),
                id);
    }

    public void deleteEvent(UUID id) {
        db.update("delete from events where id=?", id);
    }

    public void state(UUID id, String status, Boolean approved, Boolean pending, Boolean sales) {
        db.update(
                "update events set"
                    + " status=coalesce(?::event_status,status),is_approved=coalesce(?,is_approved),is_pending_approval=coalesce(?,is_pending_approval),is_sales_active=coalesce(?,is_sales_active),published_at=case"
                    + " when ?='PUBLISHED' then coalesce(published_at,now()) else published_at"
                    + " end,updated_at=now() where id=?",
                status,
                approved,
                pending,
                sales,
                status,
                id);
    }

    public boolean slugExists(String slug) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        "select exists(select 1 from events where slug=?)", Boolean.class, slug));
    }

    public List<Map<String, Object>> projections(UUID eid) {
        return db.queryForList(
                "select * from event_ticket_type_projection where event_id=? order by updated_at",
                eid);
    }

    public void upsertTicketProjection(UUID eid, TicketCatalogSnapshot t) {
        db.update(
                "insert into"
                    + " event_ticket_type_projection(id,event_id,name,description,price,total_quantity,sold_quantity,max_per_order,is_active,source_event_id,updated_at)"
                    + " values(?,?,?,?,?,?,?,?,?,?,coalesce(?,now())) on conflict(id) do update set"
                    + " name=excluded.name,description=excluded.description,price=excluded.price,total_quantity=excluded.total_quantity,sold_quantity=excluded.sold_quantity,max_per_order=excluded.max_per_order,is_active=excluded.is_active,source_event_id=excluded.source_event_id,updated_at=excluded.updated_at",
                t.getId(),
                eid,
                t.getName(),
                t.getDescription(),
                t.getPrice(),
                t.getTotalQuantity(),
                t.getSoldQuantity(),
                t.getMaxPerOrder(),
                t.getActive(),
                eid,
                ts(t.getUpdatedAt()));
    }

    public @Transactional void replaceTicketProjections(
            UUID eid, List<TicketCatalogSnapshot> snapshots) {
        if (snapshots == null) return;
        if (snapshots.isEmpty())
            db.update("delete from event_ticket_type_projection where event_id=?", eid);
        else {
            String marks = String.join(",", Collections.nCopies(snapshots.size(), "?"));
            List<Object> args = new ArrayList<>();
            args.add(eid);
            snapshots.forEach(t -> args.add(t.getId()));
            db.update(
                    "delete from event_ticket_type_projection where event_id=? and id not in ("
                            + marks
                            + ")",
                    args.toArray());
            snapshots.forEach(t -> upsertTicketProjection(eid, t));
        }
    }

    public int acceptedInvitationCount(UUID eid) {
        Integer n =
                db.queryForObject(
                        "select count(*) from invitations where event_id=? and"
                                + " status='ACCEPTED'::invite_status",
                        Integer.class,
                        eid);
        return n == null ? 0 : n;
    }

    public List<Map<String, Object>> schedules(UUID eid) {
        return db.queryForList(
                "select * from event_schedules where event_id=? order by sort_order,start_time",
                eid);
    }

    public List<Map<String, Object>> timelines(UUID eid) {
        return db.queryForList(
                "select * from event_timelines where event_id=? order by sort_order,due_date", eid);
    }

    public Optional<Map<String, Object>> child(String table, UUID id, UUID eid) {
        return one("select * from " + table + " where id=? and event_id=?", id, eid);
    }

    public UUID insertSchedule(UUID eid, ScheduleRequest r) {
        UUID id = UUID.randomUUID();
        db.update(
                "insert into"
                    + " event_schedules(id,event_id,title,description,start_time,end_time,speaker,location,icon,sort_order)"
                    + " values(?,?,?,?,?,?,?,?,?,?)",
                id,
                eid,
                r.getTitle(),
                r.getDescription(),
                ts(r.getStartTime()),
                ts(r.getEndTime()),
                r.getSpeaker(),
                r.getLocation(),
                r.getIcon(),
                n(r.getSortOrder()));
        return id;
    }

    public void updateSchedule(UUID id, UUID eid, ScheduleRequest r) {
        db.update(
                "update event_schedules set"
                    + " title=coalesce(?,title),description=coalesce(?,description),start_time=coalesce(?,start_time),end_time=coalesce(?,end_time),speaker=coalesce(?,speaker),location=coalesce(?,location),icon=coalesce(?,icon),sort_order=coalesce(?,sort_order),updated_at=now()"
                    + " where id=? and event_id=?",
                r.getTitle(),
                r.getDescription(),
                ts(r.getStartTime()),
                ts(r.getEndTime()),
                r.getSpeaker(),
                r.getLocation(),
                r.getIcon(),
                r.getSortOrder(),
                id,
                eid);
    }

    public UUID insertTimeline(UUID eid, TimelineRequest r) {
        UUID id = UUID.randomUUID();
        db.update(
                "insert into"
                    + " event_timelines(id,event_id,title,description,due_date,status,assignee,priority,progress,sort_order)"
                    + " values(?,?,?,?,?,?,?,?,?,?)",
                id,
                eid,
                r.getTitle(),
                r.getDescription(),
                ts(r.getDueDate()),
                or(r.getStatus(), "PENDING"),
                r.getAssignee(),
                or(r.getPriority(), "NORMAL"),
                n(r.getProgress()),
                n(r.getSortOrder()));
        return id;
    }

    public void updateTimeline(UUID id, UUID eid, TimelineRequest r) {
        db.update(
                "update event_timelines set"
                    + " title=coalesce(?,title),description=coalesce(?,description),due_date=coalesce(?,due_date),status=coalesce(?,status),assignee=coalesce(?,assignee),priority=coalesce(?,priority),progress=coalesce(?,progress),sort_order=coalesce(?,sort_order),updated_at=now()"
                    + " where id=? and event_id=?",
                r.getTitle(),
                r.getDescription(),
                ts(r.getDueDate()),
                r.getStatus(),
                r.getAssignee(),
                r.getPriority(),
                r.getProgress(),
                r.getSortOrder(),
                id,
                eid);
    }

    public void deleteChild(String table, UUID id, UUID eid) {
        db.update("delete from " + table + " where id=? and event_id=?", id, eid);
    }

    public List<Map<String, Object>> venues(UUID owner) {
        return db.queryForList("select * from venues where organizer_id=? order by name", owner);
    }

    public Optional<Map<String, Object>> venue(UUID id, UUID owner) {
        return one("select * from venues where id=? and organizer_id=?", id, owner);
    }

    public UUID insertVenue(UUID owner, VenueRequest r) {
        UUID id = UUID.randomUUID();
        db.update(
                "insert into venues(id,organizer_id,name,address,city,capacity,image_url)"
                        + " values(?,?,?,?,?,?,?)",
                id,
                owner,
                r.getName(),
                r.getAddress(),
                r.getCity(),
                r.getCapacity(),
                r.getImageUrl());
        return id;
    }

    public void updateVenue(UUID id, UUID owner, VenueRequest r) {
        db.update(
                "update venues set"
                    + " name=coalesce(?,name),address=coalesce(?,address),city=coalesce(?,city),capacity=coalesce(?,capacity),image_url=coalesce(?,image_url),updated_at=now()"
                    + " where id=? and organizer_id=?",
                r.getName(),
                r.getAddress(),
                r.getCity(),
                r.getCapacity(),
                r.getImageUrl(),
                id,
                owner);
    }

    public void deleteVenue(UUID id, UUID owner) {
        db.update("delete from venues where id=? and organizer_id=?", id, owner);
    }

    public List<Map<String, Object>> invitations(UUID eid) {
        return db.queryForList(
                "select i.*,e.title event_title from invitations i join events e on e.id=i.event_id"
                        + " where i.event_id=? order by i.created_at desc",
                eid);
    }

    public List<UUID> insertInvites(UUID eid, UUID owner, InvitationRequest r) {
        List<UUID> ids = new ArrayList<>();
        for (String email : r.getEmails()) {
            if (db.queryForObject(
                    "select exists(select 1 from invitations where event_id=? and email=?)",
                    Boolean.class,
                    eid,
                    email)) continue;
            UUID id = UUID.randomUUID();
            db.update(
                    "insert into invitations(id,event_id,invited_by,email,token) values(?,?,?,?,?)",
                    id,
                    eid,
                    owner,
                    email,
                    UUID.randomUUID().toString());
            ids.add(id);
        }
        return ids;
    }

    public Optional<Map<String, Object>> invite(String token) {
        return one(
                "select i.*,e.title event_title from invitations i join events e on e.id=i.event_id"
                        + " where i.token=?",
                token);
    }

    public void acceptInvite(UUID id) {
        db.update(
                "update invitations set"
                    + " status='ACCEPTED'::invite_status,responded_at=now(),updated_at=now() where"
                    + " id=?",
                id);
    }

    public void outbox(
            UUID id,
            UUID aggregateId,
            String type,
            Map<String, Object> payload,
            String correlationId,
            String topic) {
        try {
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("eventId", id);
            envelope.put("eventType", type);
            envelope.put("eventVersion", 1);
            envelope.put("schemaVersion", "v1");
            envelope.put("aggregateId", aggregateId);
            envelope.put("aggregateType", "Event");
            envelope.put("occurredAt", java.time.Instant.now().toString());
            envelope.put("producer", "event-service");
            envelope.put("correlationId", correlationId);
            envelope.put("causationId", correlationId);
            envelope.put("userId", payload.get("organizerId"));
            envelope.put("organizationId", null);
            envelope.put("payload", payload);
            String body =
                    new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(envelope);
            db.update(
                    "insert into"
                        + " event_outbox(event_id,topic,event_key,event_type,correlation_id,payload,occurred_at)"
                        + " values(?,?,?,?,?,?::jsonb,now()) on conflict(event_id) do nothing",
                    id,
                    topic,
                    aggregateId.toString(),
                    type,
                    correlationId,
                    body);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot serialize event outbox", e);
        }
    }

    public List<Map<String, Object>> claimOutbox(String worker, int limit) {
        return db.queryForList(
                "with candidates as (select event_id from event_outbox where published_at is null"
                    + " and dead_lettered_at is null and next_attempt_at<=now() and (locked_at is"
                    + " null or locked_at<now()-interval '5 minutes') order by occurred_at for"
                    + " update skip locked limit ?) update event_outbox o set"
                    + " locked_at=now(),locked_by=? from candidates c where o.event_id=c.event_id"
                    + " returning o.*",
                limit,
                worker);
    }

    public void markOutboxPublished(UUID id, String worker) {
        db.update(
                "update event_outbox set"
                        + " published_at=now(),locked_at=null,locked_by=null,last_error=null where"
                        + " event_id=? and locked_by=?",
                id,
                worker);
    }

    public void markOutboxFailed(UUID id, String worker, String error, int maxAttempts) {
        db.update(
                "update event_outbox set"
                    + " attempts=attempts+1,last_error=?,next_attempt_at=now()+(least(attempts+1,10)*interval"
                    + " '10 seconds'),dead_lettered_at=case when attempts+1>=? then now() else"
                    + " dead_lettered_at end,dead_letter_reason=case when attempts+1>=? then ? else"
                    + " dead_letter_reason end,locked_at=null,locked_by=null where event_id=? and"
                    + " locked_by=?",
                error,
                maxAttempts,
                maxAttempts,
                error,
                id,
                worker);
    }

    public boolean beginInbox(UUID messageId, String type, String correlationId) {
        return db.update(
                        "insert into event_inbox(event_id,event_type,correlation_id) values(?,?,?)"
                                + " on conflict(event_id) do nothing",
                        messageId,
                        type,
                        correlationId)
                > 0;
    }

    public void incrementMetric(UUID eventId, String column) {
        Set<String> allowed =
                Set.of(
                        "page_views",
                        "ticket_clicks",
                        "checkout_count",
                        "completed_count",
                        "checked_in_count");
        if (!allowed.contains(column))
            throw new IllegalArgumentException("Unsupported metric column");
        ensureMetric(eventId);
        db.update(
                "update event_owned_metrics set "
                        + column
                        + "="
                        + column
                        + "+1,updated_at=now() where event_id=?",
                eventId);
    }

    public List<Map<String, Object>> templates(UUID owner) {
        return db.queryForList(
                "select * from event_templates where organizer_id=? order by created_at desc",
                owner);
    }

    public UUID insertTemplate(
            UUID owner, TemplateRequest r, String json1, String json2, String json3) {
        UUID id = UUID.randomUUID();
        db.update(
                "insert into"
                    + " event_templates(id,organizer_id,name,description,category,venue,address,city,banner_url,tags,ticket_types_json,schedules_json,timelines_json)"
                    + " values(?,?,?,?,?::event_category,?,?,?,?,? ,?::jsonb,?::jsonb,?::jsonb)",
                id,
                owner,
                r.getName(),
                r.getDescription(),
                r.getCategory(),
                r.getVenue(),
                r.getAddress(),
                r.getCity(),
                r.getBannerUrl(),
                arr(r.getTags()),
                json1,
                json2,
                json3);
        return id;
    }

    public Optional<Map<String, Object>> review(UUID eid, UUID uid) {
        return one(
                "select r.*,e.title event_title,e.banner_url event_banner_url from reviews r join"
                        + " events e on e.id=r.event_id where r.event_id=? and r.user_id=?",
                eid,
                uid);
    }

    public List<Map<String, Object>> reviews(UUID uid) {
        return db.queryForList(
                "select r.*,e.title event_title,e.banner_url event_banner_url from reviews r join"
                    + " events e on e.id=r.event_id where r.user_id=? order by r.created_at desc",
                uid);
    }

    public List<Map<String, Object>> eventReviews(UUID eid) {
        return db.queryForList(
                "select r.*,e.title event_title,e.banner_url event_banner_url from reviews r join"
                    + " events e on e.id=r.event_id where r.event_id=? and r.is_public=true order"
                    + " by r.created_at desc",
                eid);
    }

    public UUID upsertReview(UUID uid, ReviewRequest r) {
        UUID id =
                review(r.getEventId(), uid).map(x -> (UUID) x.get("id")).orElse(UUID.randomUUID());
        db.update(
                "insert into reviews(id,event_id,user_id,rating,comment) values(?,?,?,?,?) on"
                        + " conflict(event_id,user_id) do update set"
                        + " rating=excluded.rating,comment=excluded.comment,updated_at=now()",
                id,
                r.getEventId(),
                uid,
                r.getRating(),
                r.getComment());
        return id;
    }

    public List<Map<String, Object>> adminEvents(String status) {
        return status == null
                ? db.queryForList("select * from events order by created_at desc")
                : db.queryForList(
                        "select * from events where status=?::event_status order by created_at"
                                + " desc",
                        status);
    }

    public void adminState(UUID id, String state) {
        if ("APPROVE".equals(state)) state(id, null, true, false, null);
        else state(id, "CANCELLED", false, false, null);
    }

    public EventMetricResponse metric(UUID id) {
        Map<String, Object> m =
                one("select * from event_owned_metrics where event_id=?", id)
                        .orElseGet(
                                () -> {
                                    db.update(
                                            "insert into event_owned_metrics(event_id) values(?) on"
                                                    + " conflict do nothing",
                                            id);
                                    return one(
                                                    "select * from event_owned_metrics where"
                                                            + " event_id=?",
                                                    id)
                                            .orElse(Map.of());
                                });
        EventMetricResponse x = new EventMetricResponse();
        x.setEventId(id);
        x.setPageViews(longv(m, "page_views"));
        x.setTicketClicks(longv(m, "ticket_clicks"));
        x.setCheckoutCount(longv(m, "checkout_count"));
        x.setCompletedCount(longv(m, "completed_count"));
        x.setCheckedInCount(longv(m, "checked_in_count"));
        return x;
    }

    public void saveSetting(String k, String v, String type, UUID by) {
        db.update(
                "insert into event_settings(setting_key,setting_value,value_type,updated_by)"
                    + " values(?,?,?,?) on conflict(setting_key) do update set"
                    + " setting_value=excluded.setting_value,value_type=excluded.value_type,updated_by=excluded.updated_by,updated_at=now()",
                k,
                v,
                type,
                by);
    }

    public List<Map<String, Object>> settings() {
        return db.queryForList("select * from event_settings order by setting_key");
    }

    private void ensureMetric(UUID id) {
        db.update("insert into event_owned_metrics(event_id) values(?) on conflict do nothing", id);
    }

    private static Object ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static String tz(String x) {
        return x == null || x.isBlank() ? "UTC" : x;
    }

    private static String cat(String x) {
        return x == null || x.isBlank() ? "OTHER" : x.toUpperCase();
    }

    private static String catNullable(String x) {
        return x == null || x.isBlank() ? null : x.toUpperCase();
    }

    private static String or(String x, String d) {
        return x == null || x.isBlank() ? d : x;
    }

    private static int n(Integer x) {
        return x == null ? 0 : x;
    }

    private static String[] arr(List<String> x) {
        return x == null ? new String[0] : x.toArray(String[]::new);
    }

    private static String[] arrNullable(List<String> x) {
        return x == null ? null : x.toArray(String[]::new);
    }

    private static long longv(Map<String, Object> m, String k) {
        Object x = m.get(k);
        return x instanceof Number n ? n.longValue() : 0;
    }
}
