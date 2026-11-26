package com.skatingcoach.access;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DevSessionRegistry {
    public static final UUID DEMO_ACTOR_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    public static final UUID DEMO_ATHLETE_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final byte[] configuredApiTokenBytes;

    public DevSessionRegistry() { this(Clock.systemUTC(), ""); }
    DevSessionRegistry(Clock clock) { this(clock, ""); }

    @Autowired
    public DevSessionRegistry(@Value("${skating.auth.api-token:}") String configuredApiToken) {
        this(Clock.systemUTC(), configuredApiToken);
    }

    DevSessionRegistry(Clock clock, String configuredApiToken) {
        this.clock = clock;
        String trimmed = configuredApiToken == null ? "" : configuredApiToken.strip();
        this.configuredApiTokenBytes = trimmed.length() >= 24 ? trimmed.getBytes(StandardCharsets.UTF_8) : null;
    }

    public Session create() {
        Instant now = clock.instant();
        sessions.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        Session session = new Session(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes),
                new CurrentActor(DEMO_ACTOR_ID, DEMO_ATHLETE_ID), now.plus(Duration.ofHours(8)));
        sessions.put(session.token(), session);
        return session;
    }

    public Optional<CurrentActor> authenticate(String token) {
        if (token == null || token.isBlank()) return Optional.empty();
        String trimmed = token.strip();
        if (configuredApiTokenBytes != null
                && MessageDigest.isEqual(configuredApiTokenBytes, trimmed.getBytes(StandardCharsets.UTF_8))) {
            return Optional.of(new CurrentActor(DEMO_ACTOR_ID, DEMO_ATHLETE_ID));
        }
        Session session = sessions.get(trimmed);
        if (session == null) return Optional.empty();
        if (!session.expiresAt().isAfter(clock.instant())) {
            sessions.remove(trimmed);
            return Optional.empty();
        }
        return Optional.of(session.actor());
    }

    public record Session(String token, CurrentActor actor, Instant expiresAt) {}
}
