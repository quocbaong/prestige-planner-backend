package com.prestigeplanner.event.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.prestigeplanner.event.dto.request.EventFilterRequest;
import com.prestigeplanner.event.dto.response.EventSummaryResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.repository.EventRepositoryCustomImpl;
import com.prestigeplanner.event.service.impl.EventQueryServiceImpl;
import com.prestigeplanner.event.support.EventResponseMapper;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class EventPublicFilterTest {
    @Test
    void sortingHappensBeforePaginationAndUnknownValuesKeepNewestOrder() {
        EventRepository repository = mock(EventRepository.class);
        EventResponseMapper mapper = mock(EventResponseMapper.class);
        Event newest = Event.builder().title("newest").startDate(Instant.parse("2030-03-01T00:00:00Z")).currentAttendees(2).build();
        Event popular = Event.builder().title("popular").startDate(Instant.parse("2030-02-01T00:00:00Z")).currentAttendees(9).build();
        Event early = Event.builder().title("early").startDate(Instant.parse("2030-01-01T00:00:00Z")).currentAttendees(1).build();
        when(repository.events(isNull(), isNull(), any())).thenReturn(List.of(newest, popular, early));
        when(mapper.summary(any())).thenAnswer(call -> {
            EventSummaryResponse result = new EventSummaryResponse();
            Event source = call.getArgument(0);
            result.setTitle(source.getTitle());
            result.setStartDate(source.getStartDate());
            result.setCurrentAttendees(source.getCurrentAttendees());
            return result;
        });
        EventQueryServiceImpl service = new EventQueryServiceImpl(repository, mapper);
        EventFilterRequest filter = new EventFilterRequest();
        for (String sort : new String[]{"newest", "", "unknown"}) {
            filter.setSort(sort);
            assertThat(service.page(filter, 0, 1).getContent().get(0).getTitle()).isEqualTo("newest");
        }
        filter.setSort(null);
        assertThat(service.page(filter, 0, 1).getContent().get(0).getTitle()).isEqualTo("newest");
        filter.setSort("soonest");
        assertThat(service.page(filter, 0, 1).getContent().get(0).getTitle()).isEqualTo("early");
        filter.setSort("most_attended");
        assertThat(service.page(filter, 0, 1).getContent().get(0).getTitle()).isEqualTo("popular");
        assertThat(filter.getStatus()).isEqualTo("PUBLISHED");
        assertThat(filter.getEndDateFrom()).isNotNull();
    }

    @Test
    void cityIsTrimmedAndBlankIsIgnored() {
        EventRepository repository = mock(EventRepository.class);
        EventRepositoryCustomImpl custom = new EventRepositoryCustomImpl(repository, null, null, null, null, null, null, null, null);
        EventFilterRequest filter = new EventFilterRequest();
        filter.setCity("  bang  ");
        custom.events(null, null, filter);
        verify(repository).searchEvents(null, null, null, null, "bang", null, null, null, null);
        filter.setCity("   ");
        custom.events(null, null, filter);
        verify(repository).searchEvents(null, null, null, null, null, null, null, null, null);
    }
}
