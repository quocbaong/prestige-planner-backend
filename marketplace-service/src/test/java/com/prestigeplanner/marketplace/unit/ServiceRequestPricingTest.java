package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.dto.request.CreateServicePostRequest;
import com.prestigeplanner.marketplace.dto.request.SubmitProposalRequest;
import com.prestigeplanner.marketplace.entity.ServiceProposal;
import com.prestigeplanner.marketplace.entity.ServiceRequest;
import com.prestigeplanner.marketplace.repository.ServiceProposalRepository;
import com.prestigeplanner.marketplace.repository.ServiceRequestRepository;
import com.prestigeplanner.marketplace.service.impl.MarketplaceServiceImpl;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ServiceRequestPricingTest {
    private final ServiceRequestRepository requests = mock(ServiceRequestRepository.class);
    private final ServiceProposalRepository proposals = mock(ServiceProposalRepository.class);
    private final MarketplaceServiceImpl service = new MarketplaceServiceImpl(
            null, null, null, null, null, requests, proposals, null);

    private ServiceRequest post(long budget) {
        when(requests.save(any())).thenAnswer(call -> call.getArgument(0));
        return service.createServiceRequest(CreateServicePostRequest.builder()
                .categoryName("Audio").budget(budget).build(), "org", "Organizer", null, null);
    }

    @ParameterizedTest
    @ValueSource(longs = {100000, 700000, 1200000})
    void acceptsBudgetInHundredThousandSteps(long budget) {
        assertThat(post(budget).getBudget()).isEqualTo(budget);
    }

    @ParameterizedTest
    @ValueSource(longs = {-100000, 0, 99999, 150000, 1000001})
    void rejectsInvalidBudget(long budget) {
        assertThatThrownBy(() -> post(budget)).isInstanceOf(ResponseStatusException.class);
        verify(requests, never()).save(any());
    }

    private ServiceProposal propose(long price) {
        ServiceRequest post = post(500000);
        when(requests.findById(post.getId())).thenReturn(Optional.of(post));
        when(proposals.save(any())).thenAnswer(call -> call.getArgument(0));
        return service.submitProposal(SubmitProposalRequest.builder().requestId(post.getId())
                .proposedPrice(price).build(), "vendor", "Vendor", null, null, null);
    }

    @ParameterizedTest
    @ValueSource(longs = {500000, 500001, 525123})
    void acceptsBudgetOrAnyHigherWholeDongPrice(long price) {
        assertThat(propose(price).getProposedPrice()).isEqualTo(price);
    }

    @Test
    void rejectsPriceBelowPostedBudget() {
        assertThatThrownBy(() -> propose(499999)).isInstanceOf(ResponseStatusException.class);
        verify(proposals, never()).save(any());
    }
}
