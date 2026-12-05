package com.recon.ledger.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs an action at most once per (scope, Idempotency-Key).
 *
 * <ul>
 *   <li>First request: claim the key, run the action, store its response. One transaction.</li>
 *   <li>Retry, same body: return the stored response; the action does NOT run again.</li>
 *   <li>Retry, different body: {@link IdempotencyKeyReusedException}.</li>
 *   <li>Retry while the first is still running: waits for it (see {@link IdempotencyRepository#tryClaim}).</li>
 *   <li>First request failed (e.g. 422 unbalanced): its transaction rolled back, so the key was never stored,
 *       and a retry runs normally. Errors are not cached.</li>
 * </ul>
 */
@Service
public class IdempotencyService {

    private static final Pattern VALID_KEY = Pattern.compile("[\\x21-\\x7E]{1,255}"); // printable ASCII, no spaces

    private final IdempotencyRepository repository;

    public IdempotencyService(IdempotencyRepository repository) {
        this.repository = repository;
    }

    /**
     * @param action the real work. It joins THIS transaction, so the key, the work and the stored response
     *               commit together or not at all.
     */
    @Transactional
    public IdempotentResult execute(String scope, String key, String requestHash, Supplier<StoredResponse> action) {
        if (key == null || !VALID_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("Idempotency-Key must be 1-255 printable ASCII characters without spaces");
        }

        if (repository.tryClaim(scope, key, requestHash)) {
            StoredResponse response = action.get();
            repository.saveResponse(scope, key, response);
            return new IdempotentResult(response, false);
        }

        var existing = repository.find(scope, key)
                .orElseThrow(() -> new IllegalStateException("idempotency key vanished: " + key));
        if (!existing.requestHash().equals(requestHash)) {
            throw new IdempotencyKeyReusedException(key);
        }
        if (existing.responseStatus() == null) {
            // Can't happen: the response is stored in the same transaction as the claim.
            throw new IllegalStateException("idempotency key " + key + " committed without a response");
        }
        return new IdempotentResult(new StoredResponse(existing.responseStatus(), existing.responseBody()), true);
    }

    public static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
