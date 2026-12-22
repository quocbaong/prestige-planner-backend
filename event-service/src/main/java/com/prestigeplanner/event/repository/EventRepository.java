package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.Event;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface EventRepository extends JpaRepository<Event, UUID>, EventRepositoryCustom {
    @Query(value = """
            select * from events
             where organizer_id = :organizerId
               and status not in ('DRAFT', 'CANCELLED')
               and (status <> 'COMPLETED' or end_date > :now)
            """, nativeQuery = true)
    List<Event> findOpenObligations(@Param("organizerId") UUID organizerId, @Param("now") Instant now);

    @Query(value = """
            select * from events
             where (cast(:ownerId as uuid) is null
                    or organizer_id = cast(:ownerId as uuid))
               and (cast(:search as text) is null
                    or lower(title) like lower(concat('%', cast(:search as text), '%'))
                    or lower(description) like lower(concat('%', cast(:search as text), '%')))
               and (cast(:category as text) is null
                    or cast(category as text) = upper(cast(:category as text)))
               and (cast(:status as text) is null
                    or cast(status as text) = upper(cast(:status as text)))
               and (nullif(trim(cast(:city as text)), '') is null
                    or lower(city) like lower(concat('%', trim(cast(:city as text)), '%'))
                    or lower(venue) like lower(concat('%', trim(cast(:city as text)), '%'))
                    or lower(address) like lower(concat('%', trim(cast(:city as text)), '%')))
               and (cast(:startDateFrom as timestamptz) is null
                    or start_date >= cast(:startDateFrom as timestamptz))
               and (cast(:startDateTo as timestamptz) is null
                    or start_date <= cast(:startDateTo as timestamptz))
               and (cast(:endDateFrom as timestamptz) is null
                    or end_date > cast(:endDateFrom as timestamptz))
               and (cast(:featured as boolean) is null
                    or is_featured = cast(:featured as boolean))
             order by created_at desc, id desc
            """, nativeQuery = true)
    List<Event> searchEvents(
            @Param("ownerId") UUID ownerId,
            @Param("search") String search,
            @Param("category") String category,
            @Param("status") String status,
            @Param("city") String city,
            @Param("startDateFrom") Instant startDateFrom,
            @Param("startDateTo") Instant startDateTo,
            @Param("endDateFrom") Instant endDateFrom,
            @Param("featured") Boolean featured);

    @Query(value = """
            select distinct trim(city) from events
             where status = 'PUBLISHED' and end_date > :now
               and city is not null and trim(city) <> ''
             order by trim(city)
            """, nativeQuery = true)
    List<String> findActivePublishedCities(@Param("now") Instant now);

    @Modifying
    @Transactional
    @Query(value = """
            update events
               set status = 'COMPLETED'::event_status,
                   is_sales_active = false,
                   version = version + 1,
                   updated_at = now()
             where status in ('PUBLISHED', 'ON_SALE', 'SOLD_OUT', 'ONGOING')
               and end_date <= :now
            """, nativeQuery = true)
    int completeElapsedEvents(@Param("now") Instant now);

    Optional<Event> findByIdAndOrganizerId(UUID id, UUID organizerId);

    @Modifying
    @Transactional
    @Query(value = """
            insert into events(
                id, organizer_id, title, slug, description, short_desc, category,
                venue, address, city, event_format, latitude, longitude, timezone, start_date,
                end_date, registration_deadline, max_attendees, tags, banner_url,
                thumbnail_url)
            values(
                :id, :owner, :title, :slug, :description, :shortDesc,
                cast(:category as event_category), :venue, :address, :city, :eventFormat,
                :latitude, :longitude, :timezone, :startDate, :endDate,
                :registrationDeadline, :maxAttendees, cast(:tags as text[]),
                :bannerUrl, :thumbnailUrl)
            """, nativeQuery = true)
    int insertEvent(
            @Param("id") UUID id,
            @Param("owner") UUID owner,
            @Param("title") String title,
            @Param("slug") String slug,
            @Param("description") String description,
            @Param("shortDesc") String shortDesc,
            @Param("category") String category,
            @Param("venue") String venue,
            @Param("address") String address,
            @Param("city") String city,
            @Param("eventFormat") String eventFormat,
            @Param("latitude") Double latitude,
            @Param("longitude") Double longitude,
            @Param("timezone") String timezone,
            @Param("startDate") Instant startDate,
            @Param("endDate") Instant endDate,
            @Param("registrationDeadline") Instant registrationDeadline,
            @Param("maxAttendees") Integer maxAttendees,
            @Param("tags") String tags,
            @Param("bannerUrl") String bannerUrl,
            @Param("thumbnailUrl") String thumbnailUrl);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = """
            update events set
                title = coalesce(:title, title),
                slug = coalesce(:slug, slug),
                description = coalesce(:description, description),
                short_desc = coalesce(:shortDesc, short_desc),
                category = coalesce(cast(:category as event_category), category),
                venue = coalesce(:venue, venue),
                address = coalesce(:address, address),
                city = coalesce(:city, city),
                event_format = coalesce(:eventFormat, event_format),
                latitude = coalesce(:latitude, latitude),
                longitude = coalesce(:longitude, longitude),
                timezone = coalesce(:timezone, timezone),
                start_date = coalesce(:startDate, start_date),
                end_date = coalesce(:endDate, end_date),
                registration_deadline = coalesce(:registrationDeadline, registration_deadline),
                max_attendees = coalesce(:maxAttendees, max_attendees),
                tags = coalesce(cast(:tags as text[]), tags),
                banner_url = coalesce(:bannerUrl, banner_url),
                thumbnail_url = coalesce(:thumbnailUrl, thumbnail_url),
                version = version + 1,
                updated_at = now()
            where id = :id
              and (cast(:expectedVersion as bigint) is null or version = :expectedVersion)
            """, nativeQuery = true)
    int updateEvent(
            @Param("id") UUID id,
            @Param("title") String title,
            @Param("slug") String slug,
            @Param("description") String description,
            @Param("shortDesc") String shortDesc,
            @Param("category") String category,
            @Param("venue") String venue,
            @Param("address") String address,
            @Param("city") String city,
            @Param("eventFormat") String eventFormat,
            @Param("latitude") Double latitude,
            @Param("longitude") Double longitude,
            @Param("timezone") String timezone,
            @Param("startDate") Instant startDate,
            @Param("endDate") Instant endDate,
            @Param("registrationDeadline") Instant registrationDeadline,
            @Param("maxAttendees") Integer maxAttendees,
            @Param("tags") String tags,
            @Param("bannerUrl") String bannerUrl,
            @Param("thumbnailUrl") String thumbnailUrl,
            @Param("expectedVersion") Long expectedVersion);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = "delete from events where id = :id", nativeQuery = true)
    void deleteEvent(@Param("id") UUID id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = """
            update events set
                status = coalesce(cast(:status as event_status), status),
                is_approved = coalesce(:approved, is_approved),
                is_pending_approval = coalesce(:pending, is_pending_approval),
                is_sales_active = coalesce(:sales, is_sales_active),
                published_at = case
                    when cast(:status as text) = 'PUBLISHED' then coalesce(published_at, now())
                    else published_at
                end,
                version = version + 1,
                updated_at = now()
            where id = :id
            """, nativeQuery = true)
    int updateState(
            @Param("id") UUID id,
            @Param("status") String status,
            @Param("approved") Boolean approved,
            @Param("pending") Boolean pending,
            @Param("sales") Boolean sales);
}
