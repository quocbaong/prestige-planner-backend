package com.prestigeplanner.user.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.prestigeplanner.user.repository.FeedbackRepository;
import com.prestigeplanner.user.service.impl.FeedbackServiceImpl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

@ExtendWith(MockitoExtension.class)
class FeedbackServiceImplTest {
    @Mock private FeedbackRepository repository;

    @Test
    void emptyFeedbackPageDoesNotCreateDemoData() {
        when(repository.findRows()).thenReturn(List.of());
        FeedbackServiceImpl service = new FeedbackServiceImpl(repository);

        var response = service.page();

        assertThat(response.getItems()).isEmpty();
        assertThat(response.getLogs()).isEmpty();
        assertThat(response.getTrendsThisMonth()).isEmpty();
        assertThat(response.getTrendsLastMonth()).isEmpty();
        assertThat(response.getSentiment().getPositive()).isZero();
        assertThat(response.getSentiment().getNeutral()).isZero();
        assertThat(response.getSentiment().getNegative()).isZero();
        verify(repository).findRows();
        verifyNoMoreInteractions(repository);
    }
}
