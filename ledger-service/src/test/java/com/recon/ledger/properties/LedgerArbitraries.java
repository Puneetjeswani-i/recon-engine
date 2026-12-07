package com.recon.ledger.properties;

import com.recon.ledger.domain.Direction;
import com.recon.ledger.domain.Posting;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;

/**
 * Random-data generators ("Arbitraries") for ledger property tests.
 *
 * <p>Key idea (your M3 Q4): random amounts almost never balance, so we build entries that are balanced
 * BY CONSTRUCTION: for each currency pick a total, then split that same total into debits and into credits.
 */
public final class LedgerArbitraries {

    private LedgerArbitraries() {
    }

    /**
     * Splits {@code total} into {@code parts} amounts, each ≥ 1, that add up to exactly {@code total}.
     * Picks parts-1 distinct "cut points" in [1, total-1] and takes the gaps between them:
     * 1000 into 3 → cuts {300, 750} → 300, 450, 250.
     */
    public static Arbitrary<List<Long>> split(long total, int parts) {
        if (parts < 1 || total < parts) {
            throw new IllegalArgumentException("can't split " + total + " into " + parts + " parts of ≥ 1");
        }
        if (parts == 1) {
            return Arbitraries.just(List.of(total));
        }
        return Arbitraries.longs().between(1, total - 1).set().ofSize(parts - 1).map(cuts -> {
            List<Long> amounts = new ArrayList<>(parts);
            long previous = 0;
            for (long cut : new TreeSet<>(cuts)) {
                amounts.add(cut - previous);
                previous = cut;
            }
            amounts.add(total - previous);
            return amounts;
        });
    }

    /** One currency's worth of postings: 1–4 debits and 1–4 credits sharing the same random total. */
    static Arbitrary<List<Posting>> balancedForCurrency(String currency, List<Long> accountIds, long maxTotal) {
        Arbitrary<Integer> debitCount = Arbitraries.integers().between(1, 4);
        Arbitrary<Integer> creditCount = Arbitraries.integers().between(1, 4);
        return Combinators.combine(debitCount, creditCount).flatAs((d, c) ->
                // jqwik deliberately mixes in "edge cases" too: the smallest and largest totals in this range
                Arbitraries.longs().between(Math.max(d, c), maxTotal)
                        .flatMap(total -> Combinators.combine(
                                split(total, d),
                                split(total, c),
                                Arbitraries.of(accountIds).list().ofSize(d + c)
                        ).as((debits, credits, accounts) -> {
                            List<Posting> postings = new ArrayList<>(d + c);
                            for (int i = 0; i < d; i++) {
                                postings.add(new Posting(accounts.get(i), Direction.DEBIT, debits.get(i), currency));
                            }
                            for (int i = 0; i < c; i++) {
                                postings.add(new Posting(accounts.get(d + i), Direction.CREDIT, credits.get(i), currency));
                            }
                            return postings;
                        })));
    }

    /**
     * A balanced list of postings in 1 or 2 currencies, in random order.
     *
     * @param accountsByCurrency which account ids may be used for each currency (in the database an account
     *                           has exactly one currency, so INR postings must go to INR accounts)
     * @param maxTotal           largest per-currency total; use Long.MAX_VALUE for pure-Java properties,
     *                           something smaller when many entries are summed in the database
     */
    public static Arbitrary<List<Posting>> balancedPostings(Map<String, List<Long>> accountsByCurrency, long maxTotal) {
        List<String> currencies = List.copyOf(accountsByCurrency.keySet());
        return Arbitraries.of(currencies).set().ofMinSize(1).ofMaxSize(currencies.size())
                .flatMap(chosen -> {
                    List<Arbitrary<List<Posting>>> perCurrency = chosen.stream()
                            .sorted()
                            .map(cur -> balancedForCurrency(cur, accountsByCurrency.get(cur), maxTotal))
                            .toList();
                    return Combinators.combine(perCurrency).as(lists -> lists.stream().flatMap(List::stream).toList());
                })
                .flatMap(Arbitraries::shuffle); // posting order must not matter
    }

    /** Pure-Java default: INR and USD, any account ids 1–20, totals up to Long.MAX_VALUE. */
    public static Arbitrary<List<Posting>> balancedPostings() {
        List<Long> ids = java.util.stream.LongStream.rangeClosed(1, 20).boxed().toList();
        return balancedPostings(Map.of("INR", ids, "USD", ids), Long.MAX_VALUE);
    }

    /**
     * Takes a balanced list and breaks it in exactly one way, chosen at random:
     * <ul>
     *   <li>ADD: one posting's amount grows by 1..1000 paise (if that doesn't overflow)</li>
     *   <li>DROP: one posting disappears</li>
     *   <li>FLIP: one posting switches DEBIT↔CREDIT</li>
     *   <li>CURRENCY: one posting switches INR↔USD. The OVERALL total still balances, only the per-currency
     *       totals don't. This is the only mutation that catches a "forgot to group by currency" bug
     *       (found in M3 step 2: without it, that bug slipped past this generator).</li>
     * </ul>
     * Every result breaks the double-entry rule: either it no longer balances in some currency,
     * or it is left with fewer than 2 postings.
     */
    public static Arbitrary<List<Posting>> unbalancedPostings() {
        return balancedPostings().flatMap(balanced -> Combinators.combine(
                Arbitraries.integers().between(0, balanced.size() - 1),
                Arbitraries.of("ADD", "DROP", "FLIP", "CURRENCY"),
                Arbitraries.longs().between(1, 1000)
        ).as((index, how, delta) -> {
            List<Posting> broken = new ArrayList<>(balanced);
            Posting p = broken.get(index);
            switch (how) {
                case "ADD" -> {
                    if (p.amount() > Long.MAX_VALUE - delta) {
                        broken.remove((int) index); // can't grow it without overflow → drop instead
                    } else {
                        broken.set(index, new Posting(p.accountId(), p.direction(), p.amount() + delta, p.currency()));
                    }
                }
                case "DROP" -> broken.remove((int) index);
                case "CURRENCY" -> broken.set(index, new Posting(p.accountId(), p.direction(), p.amount(),
                        p.currency().equals("INR") ? "USD" : "INR"));
                default -> broken.set(index, new Posting(p.accountId(),
                        p.direction() == Direction.DEBIT ? Direction.CREDIT : Direction.DEBIT, p.amount(), p.currency()));
            }
            return List.copyOf(broken);
        }));
    }
}
