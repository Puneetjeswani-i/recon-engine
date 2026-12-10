package com.recon.ledger.web;

import com.recon.ledger.domain.AccountBalance;
import com.recon.ledger.domain.AccountPosting;
import com.recon.ledger.domain.AccountType;
import com.recon.ledger.service.LedgerService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AccountController {

    static final int MAX_PAGE_SIZE = 200;

    private final LedgerService ledger;

    public AccountController(LedgerService ledger) {
        this.ledger = ledger;
    }

    /** All amounts in minor units (paise). `balance` is read from the account's normal side. */
    public record BalanceResponse(
            long accountId, String code, AccountType type, String currency,
            long totalDebits, long totalCredits, long balance) {

        static BalanceResponse from(AccountBalance b) {
            var a = b.account();
            return new BalanceResponse(a.id(), a.code(), a.type(), a.currency(),
                    b.totalDebits(), b.totalCredits(), b.balance());
        }
    }

    /** One page of postings. Pass `nextBefore` as `?before=` to get the next page; null means no more pages. */
    public record PostingsPage(List<AccountPosting> postings, Long nextBefore) {
    }

    public record AccountResponse(long id, String code, String name, AccountType type, String currency) {
    }

    /** {@code GET /accounts?code=recon_write_off}: other services know accounts by code, postings need the id. */
    @GetMapping(value = "/accounts", params = "code")
    public AccountResponse byCode(@RequestParam String code) {
        var a = ledger.accountByCode(code);
        return new AccountResponse(a.id(), a.code(), a.name(), a.type(), a.currency());
    }

    @GetMapping("/accounts/{accountId}/balance")
    public BalanceResponse balance(@PathVariable long accountId) {
        return BalanceResponse.from(ledger.balance(accountId));
    }

    @GetMapping("/accounts/{accountId}/postings")
    public PostingsPage postings(
            @PathVariable long accountId,
            @RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        List<AccountPosting> page = ledger.postings(accountId, before, limit);
        Long nextBefore = page.size() == limit ? page.getLast().postingId() : null;
        return new PostingsPage(page, nextBefore);
    }
}
