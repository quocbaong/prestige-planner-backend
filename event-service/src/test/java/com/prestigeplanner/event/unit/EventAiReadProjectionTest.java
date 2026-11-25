package com.prestigeplanner.event.unit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.controller.EventAiReadController;
import com.prestigeplanner.event.entity.*;
import com.prestigeplanner.event.repository.EventRepository;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
class EventAiReadProjectionTest {
 @Test void hiddenEventsAndUnknownHaveSameDenial() {
  var repo=mock(EventRepository.class); var controller=new EventAiReadController(repo); UUID id=UUID.randomUUID(); String expected=null;
  for (EventStatus status:List.of(EventStatus.DRAFT,EventStatus.CANCELLED,EventStatus.COMPLETED,EventStatus.PUBLISHED)) {
   when(repo.publicById(id)).thenReturn(Optional.of(Event.builder().id(id).status(status).approved(false).build()));
   var error=assertThrows(ResponseStatusException.class,()->controller.detail(id)); assertEquals(404,error.getStatusCode().value());
   if(expected==null) expected=error.getReason(); else assertEquals(expected,error.getReason());
  }
  when(repo.publicById(id)).thenReturn(Optional.empty()); assertEquals(expected,assertThrows(ResponseStatusException.class,()->controller.detail(id)).getReason());
 }
 @Test void projectionIsWhitelistedAndPageIsCapped() throws Exception {
  var repo=mock(EventRepository.class); var controller=new EventAiReadController(repo);
  var event=Event.builder().id(UUID.randomUUID()).title("Public").status(EventStatus.PUBLISHED).approved(true).bannerUrl("https://private.example").build();
  when(repo.publicById(event.getId())).thenReturn(Optional.of(event));
  when(repo.searchEvents(any(),any(),any(),any(),any(),any(),any(),any(),any())).thenReturn(Collections.nCopies(11,event));
  when(repo.schedules(event.getId())).thenReturn(List.of(EventSchedule.builder().title("Talk").location("https://private.example").build()));
  var mapper=new ObjectMapper(); var result=controller.search(mapper.readTree("{}"));
  assertEquals(10,((List<?>)result.get("items")).size()); assertEquals(true,result.get("hasMore")); assertNotNull(result.get("nextCursor"));
  String json=mapper.writeValueAsString(controller.detail(event.getId())); assertFalse(json.contains("https://private.example")); assertFalse(json.contains("bannerUrl")); assertFalse(json.contains("location"));
  assertThrows(ResponseStatusException.class,()->controller.search(mapper.readTree("{\"limit\":11}")));
 }
}
