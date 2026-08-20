package com.eventhub.phase0;

import com.eventhub.domain.entity.*;
import com.eventhub.repository.EventRepository;
import com.eventhub.service.EventShadowService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class EventShadowServiceTest {
 @Test void createsShadowFromEventServiceOwnershipSnapshot() throws Exception {
  UUID eventId=UUID.randomUUID(),ownerId=UUID.randomUUID();EventRepository repo=mock(EventRepository.class);EntityManager em=mock(EntityManager.class);RestClient.Builder builder=RestClient.builder();
  MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();EventShadowService service=new EventShadowService(repo,em,builder);ReflectionTestUtils.setField(service,"eventServiceUrl","http://event-service");ReflectionTestUtils.setField(service,"serviceToken","token");
  User owner=new User();owner.setId(ownerId);when(repo.findById(eventId)).thenReturn(Optional.empty());when(em.getReference(User.class,ownerId)).thenReturn(owner);when(repo.saveAndFlush(any())).thenAnswer(i->i.getArgument(0));
  Map<String,Object> data=new LinkedHashMap<>();data.put("eventId",eventId);data.put("organizerId",ownerId);data.put("title","Event");data.put("slug","event");data.put("description","D");data.put("category","TECH");data.put("status","DRAFT");data.put("venue","V");data.put("address","A");data.put("city","B");data.put("timezone","Asia/Bangkok");data.put("startDate","2030-01-01T00:00:00Z");data.put("endDate","2030-01-01T02:00:00Z");data.put("isApproved",false);data.put("isPendingApproval",false);data.put("isSalesActive",true);data.put("isFeatured",false);
  String json=new ObjectMapper().writeValueAsString(data);server.expect(requestTo("http://event-service/api/v1/internal/events/"+eventId+"/ownership")).andExpect(header("X-Service-Token","token")).andRespond(withSuccess(json,MediaType.APPLICATION_JSON));
  Event shadow=service.ensure(eventId,ownerId);assertThat(shadow.getId()).isEqualTo(eventId);assertThat(shadow.getTimezone()).isEqualTo("Asia/Bangkok");server.verify();
 }
}
