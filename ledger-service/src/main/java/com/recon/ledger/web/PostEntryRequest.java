package com.recon.ledger.web;

import com.recon.ledger.domain.Direction;
import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.domain.Posting;
import java.util.List;

/**
 * JSON body of POST /entries. Amounts are integer minor units (paise): 100000 = ₹1000.00.
 * Boxed types (Long, not long) so a missing field is null and gets rejected, instead of silently becoming 0.
 */
public record PostEntryRequest(String description, String reference, List<Line> postings) {

    public record Line(Long accountId, Direction direction, Long amount, String currency) {

        Posting toDomain(int index) {
            String where = "postings[" + index + "].";
            if (accountId == null) throw new IllegalArgumentException(where + "accountId is required");
            if (direction == null) throw new IllegalArgumentException(where + "direction is required (DEBIT or CREDIT)");
            if (amount == null) throw new IllegalArgumentException(where + "amount is required (integer paise)");
            if (currency == null) throw new IllegalArgumentException(where + "currency is required");
            return new Posting(accountId, direction, amount, currency);
        }
    }

    JournalEntry toDomain() {
        if (description == null) throw new IllegalArgumentException("description is required");
        if (postings == null) throw new IllegalArgumentException("postings is required");
        var lines = new java.util.ArrayList<Posting>(postings.size());
        for (int i = 0; i < postings.size(); i++) {
            if (postings.get(i) == null) throw new IllegalArgumentException("postings[" + i + "] is null");
            lines.add(postings.get(i).toDomain(i));
        }
        return JournalEntry.of(description, reference, lines);
    }
}
