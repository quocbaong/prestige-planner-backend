package com.prestigeplanner.event.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.prestigeplanner.event.repository.EventIdempotencyRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static com.prestigeplanner.event.support.EventExceptions.bad;

@Component
public class IdempotencyGuard {
    public static final String HEADER = "Idempotency-Key";
    private static final Pattern KEY_FORMAT = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private final EventIdempotencyRepository keys;
    private final ObjectWriter canonicalJson;

    public IdempotencyGuard(EventIdempotencyRepository keys, ObjectMapper mapper) {
        this.keys = keys;
        this.canonicalJson = mapper.copy()
                .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
                .writer(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public <T> Result<T> create(
            UUID actor, String operation, String key, Object request,
            Supplier<T> insert, Function<T, UUID> resourceId, Function<UUID, T> readOwned) {
        if (key == null || !KEY_FORMAT.matcher(key).matches()) {
            throw bad("Idempotency-Key must contain 1 to 64 characters from [A-Za-z0-9._:-]");
        }
        String hash = requestHash(request);

        if (keys.claim(actor, operation, key, hash)) {
            T created = insert.get();
            keys.complete(actor, operation, key, Objects.requireNonNull(resourceId.apply(created)));
            return new Result<>(created, false);
        }

        // A separate statement sees the committed claim under READ COMMITTED.
        var entry = keys.get(actor, operation, key);
        if (!hash.equals(entry.requestHash())) {
            throw new Conflict();
        }
        return new Result<>(readOwned.apply(entry.resourceId()), true);
    }

    private String requestHash(Object request) {
        try {
            byte[] body = canonicalJson.writeValueAsBytes(request);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Could not hash create request", e);
        }
    }

    public record Result<T>(T resource, boolean replayed) {}

    public static final class Conflict extends RuntimeException {
        private Conflict() {
            super("Idempotency-Key was already used with a different request");
        }
    }
}
