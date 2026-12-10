package com.recon.ledger.service;

import com.recon.common.events.EntryPosted;
import com.recon.common.events.Topics;
import com.recon.ledger.domain.Account;
import com.recon.ledger.domain.AccountBalance;
import com.recon.ledger.domain.AccountPosting;
import com.recon.ledger.domain.Direction;
import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.domain.Posting;
import com.recon.ledger.outbox.OutboxRepository;
import com.recon.ledger.persistence.LedgerRepository;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * The only way money gets into the ledger.
 *
 * <p>{@link #post} runs in ONE database transaction: the entry and all its postings are saved together,
 * or (on any exception) none of them are. Without that, a crash halfway through would leave half an entry:
 * a debit with no credit, i.e. money created out of nothing.
 */
@Service
public class LedgerService {

    private final LedgerRepository repository;
    private final OutboxRepository outbox;
    private final JsonMapper json = JsonMapper.builder().build();

    public LedgerService(LedgerRepository repository, OutboxRepository outbox) {
        this.repository = repository;
        this.outbox = outbox;
    }

    /**
     * Saves a journal entry. The entry is already balanced: {@link JournalEntry} cannot be built otherwise.
     * This method adds the checks that need the database: the accounts exist, and each posting is in its
     * account's currency.
     *
     * @return the new entry's id
     */
    @Transactional
    public long post(JournalEntry entry) {
        Map<Long, Account> accounts = loadAccounts(entry.postings());
        for (Posting posting : entry.postings()) {
            Account account = accounts.get(posting.accountId());
            if (!account.currency().equals(posting.currency())) {
                throw new CurrencyMismatchException("account " + account.code() + " is " + account.currency()
                        + " but posting is " + posting.currency());
            }
        }

        long entryId;
        try {
            entryId = repository.insertEntry(entry);
        } catch (DuplicateKeyException e) { // UNIQUE(reverses_entry_id)
            throw new EntryAlreadyReversedException(entry.reversesEntryId());
        }
        for (Posting posting : entry.postings()) {
            repository.insertPosting(entryId, posting);
        }
        announce(entryId, entry, accounts);          // outbox row: commits or rolls back WITH the entry
        updateBalanceSnapshots(entry.postings());    // still last (ADR 0001)
        return entryId;
    }

    /** Queues an {@link EntryPosted} for other services. The outbox poller sends it after COMMIT. */
    private void announce(long entryId, JournalEntry entry, Map<Long, Account> accounts) {
        var lines = entry.postings().stream()
                .map(p -> new EntryPosted.Line(accounts.get(p.accountId()).code(), p.direction().name(), p.amount(), p.currency()))
                .toList();
        var event = new EntryPosted(UUID.randomUUID(), 1, Instant.now(), entryId, entry.description(),
                entry.reference(), entry.reversesEntryId(), lines);
        outbox.insert(event.eventId(), Topics.LEDGER_ENTRIES, messageKey(entryId, entry.reference()),
                json.writeValueAsString(event));
    }

    /**
     * References look like {@code kind:subject} (capture:pay_42, refund:pay_42). The key is the subject, so
     * every entry about one payment lands on the same partition, in order. No reference → the entry id.
     */
    public static String messageKey(long entryId, String reference) {
        if (reference == null || reference.isBlank()) {
            return "entry-" + entryId;
        }
        return reference.substring(reference.indexOf(':') + 1);
    }

    /**
     * ADR 0001, applied exactly:
     * <ol>
     *   <li>net the entry's postings per account, so each account gets ONE update;</li>
     *   <li>apply them in ascending account-id order (TreeMap is sorted), so two entries touching the same
     *       accounts always lock them in the same order and can never deadlock;</li>
     *   <li>this runs last in post(), right before COMMIT, so hot rows like pg_fees stay locked briefly.</li>
     * </ol>
     */
    private void updateBalanceSnapshots(List<Posting> postings) {
        SortedMap<Long, long[]> perAccount = new TreeMap<>(); // account id → {debits, credits}
        for (Posting p : postings) {
            long[] totals = perAccount.computeIfAbsent(p.accountId(), id -> new long[2]);
            int side = p.direction() == Direction.DEBIT ? 0 : 1;
            totals[side] = Math.addExact(totals[side], p.amount());
        }
        perAccount.forEach((accountId, totals) -> repository.addToBalance(accountId, totals[0], totals[1]));
    }

    /**
     * Cancels an entry by posting its mirror image: every DEBIT becomes a CREDIT and vice versa.
     * The original entry is never touched. An entry can be reversed only once.
     *
     * @return the id of the new reversing entry
     */
    @Transactional
    public long reverse(long entryId, String reason) {
        if (!repository.entryExists(entryId)) {
            throw new EntryNotFoundException(entryId);
        }
        List<Posting> mirrored = repository.findPostingsOfEntry(entryId).stream()
                .map(p -> new Posting(p.accountId(), opposite(p.direction()), p.amount(), p.currency()))
                .toList();
        return post(new JournalEntry("Reversal of entry " + entryId + ": " + reason, null, entryId, mirrored));
    }

    @Transactional(readOnly = true)
    public Account accountByCode(String code) {
        return repository.findAccountByCode(code).orElseThrow(() -> new AccountNotFoundException(code));
    }

    @Transactional(readOnly = true)
    public AccountBalance balance(long accountId) {
        Account account = repository.findAccount(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
        long[] totals = repository.snapshotTotals(accountId); // one row, not a SUM over every posting
        return AccountBalance.of(account, totals[0], totals[1]);
    }

    @Transactional(readOnly = true)
    public List<AccountPosting> postings(long accountId, Long beforePostingId, int limit) {
        if (repository.findAccount(accountId).isEmpty()) {
            throw new AccountNotFoundException(accountId);
        }
        return repository.findPostingsOfAccount(accountId, beforePostingId, limit);
    }

    private Map<Long, Account> loadAccounts(List<Posting> postings) {
        var ids = new HashSet<Long>();
        postings.forEach(p -> ids.add(p.accountId()));
        Map<Long, Account> found = repository.findAccounts(ids).stream()
                .collect(Collectors.toMap(Account::id, Function.identity()));
        ids.removeAll(found.keySet());
        if (!ids.isEmpty()) {
            throw new AccountNotFoundException(ids);
        }
        return found;
    }

    private static Direction opposite(Direction direction) {
        return direction == Direction.DEBIT ? Direction.CREDIT : Direction.DEBIT;
    }
}
