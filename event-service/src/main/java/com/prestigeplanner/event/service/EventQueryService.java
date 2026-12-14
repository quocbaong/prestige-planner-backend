package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.EventFilterRequest;
import com.prestigeplanner.event.dto.response.*;

import java.util.*;

public interface EventQueryService {
    EventPageResponse page(EventFilterRequest filter, int page, int size);

    List<String> cities();

    List<EventSummaryResponse> featured();

    List<EventSummaryResponse> upcoming();

    EventDetailResponse detail(UUID id);

    List<ScheduleResponse> schedules(UUID id);

    List<TimelineResponse> timelines(UUID id);
}
