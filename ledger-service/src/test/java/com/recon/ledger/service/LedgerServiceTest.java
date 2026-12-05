package com.recon.ledger.service;

import static com.recon.ledger.domain.Posting.credit;
import static com.recon.ledger.domain.Posting.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;

import com.recon.ledger.domain.AccountPosting;
import com.recon.ledger.domain.Direction;
import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.persistence.LedgerRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@Testcontainers
class LedgerServiceTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    LedgerService ledger;

    @Autowired
    JdbcClient jdbc;

    /** A spy wraps the real repository: it behaves normally unless a test tells it to fail. */
    @MockitoSpyBean
    LedgerRepository repository;

    // The journal is append-only, so tests can't clean up after themselves.
    // Instead each test gets its own brand-new accounts and starts from zero balances.
    long bank;
    long merchant;
    long usdWallet;

    @BeforeEach
    void freshAccounts() {
        bank = newAccount("ASSET", "INR");
        merchant = newAccount("LIABILITY", "INR");
        usdWallet = newAccount("ASSET", "USD");
    }

    @Test
    void postedEntryMovesBothBalances() {
        ledger.post(JournalEntry.of("capture", "pay_1", List.of(
                debit(bank, 100_000, "INR"),
                credit(merchant, 100_000, "INR"))));

        var bankBalance = ledger.balance(bank);
        assertThat(bankBalance.totalDebits()).isEqualTo(100_000);
        assertThat(bankBalance.totalCredits()).isZero();
        assertThat(bankBalance.balance()).isEqualTo(100_000);  // asset: debits − credits
        assertThat(ledger.balance(merchant).balance()).isEqualTo(100_000); // liability: credits − debits
    }

    @Test
    void entryAndPostingsAreSavedTogetherOrNotAtAll() {
        long entriesBefore = countEntries();
        // Let the entry header and the first posting insert normally, then "crash" on the merchant posting.
        doThrow(new RuntimeException("simulated crash halfway through"))
                .when(repository).insertPosting(anyLong(), argThat(p -> p.accountId() == merchant));

        assertThatThrownBy(() -> ledger.post(JournalEntry.of("half entry", null, List.of(
                debit(bank, 100_000, "INR"),
                credit(merchant, 100_000, "INR")))))
                .hasMessageContaining("simulated crash");

        // The transaction rolled back: no orphan entry header, no lonely debit, so no money was created.
        assertThat(countEntries()).isEqualTo(entriesBefore);
        assertThat(ledger.balance(bank).totalDebits()).isZero();
    }

    @Test
    void rejectsPostingToAnAccountThatDoesNotExist() {
        assertThatThrownBy(() -> ledger.post(JournalEntry.of("ghost", null, List.of(
                debit(bank, 500, "INR"),
                credit(999_999, 500, "INR")))))
                .isInstanceOf(AccountNotFoundException.class)
                .hasMessageContaining("999999");
    }

    @Test
    void rejectsPostingInADifferentCurrencyThanTheAccount() {
        // Balanced in USD, but `bank` is an INR account. You can't put dollars in a rupee bucket.
        assertThatThrownBy(() -> ledger.post(JournalEntry.of("wrong currency", null, List.of(
                debit(bank, 100, "USD"),
                credit(usdWallet, 100, "USD")))))
                .isInstanceOf(CurrencyMismatchException.class)
                .hasMessageContaining("INR");
    }

    @Test
    void reversalCancelsTheEntryAndKeepsTheOriginal() {
        long wrong = ledger.post(JournalEntry.of("oops, 5000 not 500", "pay_9", List.of(
                debit(bank, 500_000, "INR"),
                credit(merchant, 500_000, "INR"))));

        long reversal = ledger.reverse(wrong, "wrong amount");
        ledger.post(JournalEntry.of("correct", "pay_9", List.of(
                debit(bank, 50_000, "INR"),
                credit(merchant, 50_000, "INR"))));

        assertThat(ledger.balance(merchant).balance()).isEqualTo(50_000);  // your Q3 answer, now running code
        assertThat(ledger.balance(merchant).totalCredits()).isEqualTo(550_000); // history kept: 5000 + 500
        assertThat(repository.findPostingsOfEntry(wrong)).hasSize(2);           // original untouched
        assertThat(repository.findPostingsOfEntry(reversal))
                .extracting(p -> p.direction())
                .containsExactly(Direction.CREDIT, Direction.DEBIT);             // mirror image
    }

    @Test
    void anEntryCanOnlyBeReversedOnce() {
        long entry = ledger.post(JournalEntry.of("capture", null, List.of(
                debit(bank, 1_000, "INR"),
                credit(merchant, 1_000, "INR"))));
        ledger.reverse(entry, "first");

        assertThatThrownBy(() -> ledger.reverse(entry, "second"))
                .isInstanceOf(EntryAlreadyReversedException.class);
        assertThat(ledger.balance(merchant).balance()).isZero(); // not reversed twice into -1000
    }

    @Test
    void reversingAMissingEntryFails() {
        assertThatThrownBy(() -> ledger.reverse(888_888, "nope")).isInstanceOf(EntryNotFoundException.class);
    }

    @Test
    void accountPostingsAreNewestFirstAndPageable() {
        for (int i = 1; i <= 3; i++) {
            ledger.post(JournalEntry.of("capture " + i, "pay_" + i, List.of(
                    debit(bank, i * 100L, "INR"),
                    credit(merchant, i * 100L, "INR"))));
        }

        List<AccountPosting> page1 = ledger.postings(bank, null, 2);
        assertThat(page1).extracting(AccountPosting::description).containsExactly("capture 3", "capture 2");

        List<AccountPosting> page2 = ledger.postings(bank, page1.get(1).postingId(), 2);
        assertThat(page2).extracting(AccountPosting::description).containsExactly("capture 1");
    }

    @Test
    void balanceSnapshotAlwaysEqualsTheSumOfPostings() {
        long first = ledger.post(JournalEntry.of("capture", null, List.of(
                debit(bank, 100_000, "INR"),
                credit(merchant, 97_640, "INR"),
                credit(merchant, 2_360, "INR"))));          // same account twice → netted into one update
        ledger.reverse(first, "test");
        ledger.post(JournalEntry.of("capture again", null, List.of(
                debit(bank, 5_000, "INR"),
                credit(merchant, 5_000, "INR"))));
        doThrow(new RuntimeException("crash")).when(repository).addToBalance(anyLong(), anyLong(), anyLong());
        assertThatThrownBy(() -> ledger.post(JournalEntry.of("crashes in the snapshot step", null, List.of(
                debit(bank, 777, "INR"),
                credit(merchant, 777, "INR"))))).hasMessage("crash");

        assertThat(repository.accountsWhereSnapshotDisagreesWithPostings()).isEmpty();
        assertThat(ledger.balance(bank).balance()).isEqualTo(5_000);
        assertThat(ledger.balance(merchant).totalCredits()).isEqualTo(105_000);
    }

    @Test
    void unknownAccountBalanceFails() {
        assertThatThrownBy(() -> ledger.balance(777_777)).isInstanceOf(AccountNotFoundException.class);
    }

    private long newAccount(String type, String currency) {
        return jdbc.sql("INSERT INTO accounts (code, name, type, currency) VALUES (:code, 'test', :type, :cur) RETURNING id")
                .param("code", "test_" + UUID.randomUUID())
                .param("type", type)
                .param("cur", currency)
                .query(Long.class)
                .single();
    }

    private long countEntries() {
        return jdbc.sql("SELECT count(*) FROM journal_entries").query(Long.class).single();
    }
}
