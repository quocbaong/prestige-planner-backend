package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.entity.LedgerAccount;
import com.prestigeplanner.payment.repository.LedgerRepository;
import com.prestigeplanner.payment.service.JournalService;
import com.prestigeplanner.payment.service.JournalService.Posting;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The ledger's two promises: an entry is written whole or not at all, and a replayed idempotency key
 * writes nothing. The regression these pin is a call that reaches {@code insertEntry} and then dies in
 * {@code requireBalanced} — which would leave a header with no lines, i.e. money that moved nowhere.
 */
class JournalServiceTest {
    private LedgerRepository ledger;
    private JournalService journal;

    @BeforeEach
    void setUp() {
        ledger = mock(LedgerRepository.class);
        journal = new JournalService(ledger);
    }

    @Test
    void postsEveryLineOfABalancedEntry() {
        UUID organizer = UUID.randomUUID();
        UUID reference = UUID.randomUUID();
        when(ledger.insertEntry(any(), any(), any(), any(), any(), any())).thenReturn(1);

        boolean posted = journal.post("CAPTURE", "REGISTRATION", reference, "capture:" + reference, "Capture",
                List.of(
                        Posting.debit(LedgerAccount.CASH_AT_PROVIDER, null, new BigDecimal("700.00")),
                        Posting.credit(LedgerAccount.ORGANIZER_PAYABLE, organizer, new BigDecimal("630.00")),
                        Posting.credit(LedgerAccount.PLATFORM_FEE_REVENUE, null, new BigDecimal("70.00"))));

        assertThat(posted).isTrue();
        verify(ledger).insertLine(any(), any(), eq("CASH_AT_PROVIDER"), isNull(),
                eq(new BigDecimal("700.00")), eq(BigDecimal.ZERO));
        verify(ledger).insertLine(any(), any(), eq("ORGANIZER_PAYABLE"), eq(organizer),
                eq(BigDecimal.ZERO), eq(new BigDecimal("630.00")));
        verify(ledger).insertLine(any(), any(), eq("PLATFORM_FEE_REVENUE"), isNull(),
                eq(BigDecimal.ZERO), eq(new BigDecimal("70.00")));
    }

    @Test
    void rejectsAnUnbalancedEntryBeforeWritingAnything() {
        UUID organizer = UUID.randomUUID();

        assertThatThrownBy(() -> journal.post("CAPTURE", "REGISTRATION", UUID.randomUUID(), "key", null,
                List.of(
                        Posting.debit(LedgerAccount.CASH_AT_PROVIDER, null, new BigDecimal("700.00")),
                        Posting.credit(LedgerAccount.ORGANIZER_PAYABLE, organizer, new BigDecimal("600.00")))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not balance");

        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsALineThatMovesBothSidesOrNeither() {
        List<Posting> bothSides = List.of(new Posting(LedgerAccount.CASH_AT_PROVIDER, null,
                new BigDecimal("100.00"), new BigDecimal("100.00")));
        List<Posting> neitherSide = List.of(new Posting(LedgerAccount.CASH_AT_PROVIDER, null,
                BigDecimal.ZERO, BigDecimal.ZERO));

        assertThatThrownBy(() -> journal.post("CAPTURE", "REGISTRATION", UUID.randomUUID(), "k1", null, bothSides))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exactly one side");
        assertThatThrownBy(() -> journal.post("CAPTURE", "REGISTRATION", UUID.randomUUID(), "k2", null, neitherSide))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exactly one side");

        verifyNoInteractions(ledger);
    }

    @Test
    void replayingAnIdempotencyKeyWritesNoSecondEntry() {
        UUID organizer = UUID.randomUUID();
        when(ledger.insertEntry(any(), any(), any(), any(), any(), any())).thenReturn(0);
        List<Posting> postings = List.of(
                Posting.debit(LedgerAccount.CASH_AT_PROVIDER, null, new BigDecimal("700.00")),
                Posting.credit(LedgerAccount.ORGANIZER_PAYABLE, organizer, new BigDecimal("700.00")));

        boolean posted = journal.post("CAPTURE", "REGISTRATION", UUID.randomUUID(), "capture:same", null, postings);

        assertThat(posted).isFalse();
        verify(ledger, never()).insertLine(any(), any(), any(), any(), any(), any());
    }
}
