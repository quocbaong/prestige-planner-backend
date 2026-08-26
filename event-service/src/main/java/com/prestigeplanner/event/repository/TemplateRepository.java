package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventTemplate;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
public interface TemplateRepository extends JpaRepository<EventTemplate, UUID> {
    List<EventTemplate> findByOrganizerIdOrderByCreatedAtDesc(UUID organizerId);

    @Modifying
    @Transactional
    @Query(value = """
            insert into event_templates(
                id,organizer_id,name,description,category,venue,address,city,banner_url,
                tags,ticket_types_json,schedules_json,timelines_json,created_at,updated_at)
            values(:id,:organizerId,:name,:description,cast(:category as event_category),
                   :venue,:address,:city,:bannerUrl,cast(:tags as text[]),
                   cast(:ticketTypes as jsonb),cast(:schedules as jsonb),cast(:timelines as jsonb),
                   now(),now())
            """, nativeQuery = true)
    int insertTemplate(
            @Param("id") UUID id,
            @Param("organizerId") UUID organizerId,
            @Param("name") String name,
            @Param("description") String description,
            @Param("category") String category,
            @Param("venue") String venue,
            @Param("address") String address,
            @Param("city") String city,
            @Param("bannerUrl") String bannerUrl,
            @Param("tags") String tags,
            @Param("ticketTypes") String ticketTypes,
            @Param("schedules") String schedules,
            @Param("timelines") String timelines);
}
