package com.recon.ledger.properties;

import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.domain.Posting;
import com.recon.ledger.idempotency.IdempotencyService;
import com.recon.ledger.idempotency.IdempotentResult;
import com.recon.ledger.idempotency.StoredResponse;
import com.recon.ledger.service.EntryAlreadyReversedException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;

/**
 * A random story of things happening to the ledger, e.g.
 * <pre>  post A, post B, retry A (same key), reverse B, post C, reverse B again (rejected), reverse the reversal...</pre>
 *
 * <p>Generated postings use account SLOTS 1..5 (1–3 are INR, 4–5 are USD). At run time each slot is mapped
 * to a brand-new real account, so every try starts from zero and can't see any other try's data.
 */
public record Scenario(List<Op> ops) {

    public sealed interface Op permits Post, Retry, Reverse {
    }

    /** A new payment with a fresh Idempotency-Key. */
    public record Post(List<Posting> slotPostings) implements Op {
    }

    /** The client retries an earlier Post with the SAME key and body. Must not post again. */
    public record Retry(int whichPost) implements Op {
    }

    /** Reverse an earlier entry (may be a reversal itself). Reversing the same entry twice must be refused. */
    public record Reverse(int whichEntry) implements Op {
    }

    static final Map<String, List<Long>> SLOTS = Map.of("INR", List.of(1L, 2L, 3L), "USD", List.of(4L, 5L));
    static final String[] SLOT_TYPES = {null, "ASSET", "LIABILITY", "REVENUE", "ASSET", "LIABILITY"};
    static final String[] SLOT_CURRENCIES = {null, "INR", "INR", "INR", "USD", "USD"};

    /**
     * 1–20 operations. Totals up to ₹10,000 crore (10^13 paise), so even 20 entries summed in one account
     * stay far below Long.MAX_VALUE: we're testing bookkeeping here, not overflow (pure-Java properties cover that).
     */
    public static Arbitrary<Scenario> scenarios() {
        Arbitrary<Op> post = LedgerArbitraries.balancedPostings(SLOTS, 10_000_000_000_000L).map(Post::new);
        Arbitrary<Op> retry = Arbitraries.integers().between(0, 50).map(Retry::new);
        Arbitrary<Op> reverse = Arbitraries.integers().between(0, 50).map(Reverse::new);
        return Arbitraries.frequencyOf(
                        net.jqwik.api.Tuple.of(6, post),
                        net.jqwik.api.Tuple.of(2, retry),
                        net.jqwik.api.Tuple.of(2, reverse))
                .list().ofMinSize(1).ofMaxSize(20)
                .map(Scenario::new);
    }

    /** What actually happened when the scenario ran. */
    public record Result(
            Map<Integer, Long> slotToAccount,   // slot 1..5 → real account id
            List<Long> entryIds,                // every entry that was really created, in order
            int posts, int replays, int reversals, int refusedReversals) {

        public List<Long> accountIds() {
            return List.copyOf(slotToAccount.values());
        }
    }

    /**
     * Runs the scenario against the real ledger.
     *
     * @param afterEachOp called after every operation with (slot → real account id, entries created so far),
     *                    so a property can check something DURING the story, not only at the end
     */
    public Result run(LedgerHarness h, BiConsumer<Map<Integer, Long>, List<Long>> afterEachOp) {
        Map<Integer, Long> slotToAccount = new LinkedHashMap<>();
        for (int slot = 1; slot <= 5; slot++) {
            slotToAccount.put(slot, h.newAccount(SLOT_TYPES[slot], SLOT_CURRENCIES[slot]));
        }

        List<Long> entryIds = new ArrayList<>();
        List<Post> postsDone = new ArrayList<>();
        List<String> postKeys = new ArrayList<>();
        int replays = 0;
        int reversals = 0;
        int refused = 0;

        for (Op op : ops) {
            switch (op) {
                case Post p -> {
                    String key = UUID.randomUUID().toString();
                    IdempotentResult r = submit(h, key, p, slotToAccount);
                    entryIds.add(entryId(r));
                    postsDone.add(p);
                    postKeys.add(key);
                }
                case Retry r -> {
                    if (postsDone.isEmpty()) continue;
                    int i = r.whichPost() % postsDone.size();
                    IdempotentResult res = submit(h, postKeys.get(i), postsDone.get(i), slotToAccount);
                    if (!res.replayed()) throw new AssertionError("retry with the same key was NOT replayed");
                    replays++;
                }
                case Reverse r -> {
                    if (entryIds.isEmpty()) continue;
                    long target = entryIds.get(r.whichEntry() % entryIds.size());
                    try {
                        entryIds.add(h.ledger.reverse(target, "property test"));
                        reversals++;
                    } catch (EntryAlreadyReversedException expected) {
                        refused++;
                    }
                }
            }
            afterEachOp.accept(Map.copyOf(slotToAccount), List.copyOf(entryIds));
        }
        return new Result(slotToAccount, List.copyOf(entryIds), postsDone.size(), replays, reversals, refused);
    }

    private static IdempotentResult submit(LedgerHarness h, String key, Post p, Map<Integer, Long> slotToAccount) {
        List<Posting> real = p.slotPostings().stream()
                .map(s -> new Posting(slotToAccount.get((int) s.accountId()), s.direction(), s.amount(), s.currency()))
                .toList();
        String hash = IdempotencyService.sha256(p.slotPostings().toString());
        return h.idempotency.execute("POST /entries", key, hash, () -> {
            long id = h.ledger.post(JournalEntry.of("property test", null, real));
            return new StoredResponse(201, Long.toString(id));
        });
    }

    private static long entryId(IdempotentResult r) {
        return Long.parseLong(r.response().body());
    }
}
