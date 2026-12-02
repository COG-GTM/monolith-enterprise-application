package com.mycompany.entapp.snowman.infrastructure.rest.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.net.MalformedURLException;
import java.net.URI;
import java.text.ParseException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class IapIdentity {

    private static final String ISSUER = "https://cloud.google.com/iap";
    private static final URI PUBLIC_KEYS = URI.create("https://www.gstatic.com/iap/verify/public_key-jwk");
    private static final int CLOCK_SKEW_SECONDS = 30;
    private static final int MAX_TOKEN_AGE_SECONDS = 600 + 2 * CLOCK_SKEW_SECONDS;

    private final Set<String> audiences;
    private final Set<String> adminSubjects;
    private final DefaultJWTProcessor<SecurityContext> processor;

    @Autowired
    public IapIdentity(@Value("${iap.audience}") String audience,
                       @Value("${iap.adminSubjects}") String adminSubjects) throws MalformedURLException {
        this(audience, adminSubjects, JWKSourceBuilder.<SecurityContext>create(PUBLIC_KEYS.toURL()).build());
    }

    IapIdentity(String audience, String adminSubjects, JWKSource<SecurityContext> signingKeys) {
        this.audiences = parseAudiences(audience);
        this.adminSubjects = Arrays.stream(adminSubjects.split(","))
            .map(String::trim)
            .filter(subject -> !subject.isEmpty())
            .collect(Collectors.toUnmodifiableSet());

        processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.ES256, signingKeys));
        DefaultJWTClaimsVerifier<SecurityContext> claimsVerifier = new DefaultJWTClaimsVerifier<>(audiences,
            new JWTClaimsSet.Builder().issuer(ISSUER).build(), Set.of("iat", "exp", "sub"), Set.of());
        claimsVerifier.setMaxClockSkew(CLOCK_SKEW_SECONDS);
        processor.setJWTClaimsSetVerifier(claimsVerifier);
    }

    private static Set<String> parseAudiences(String configured) {
        if (configured.isEmpty()) {
            return Set.of();
        }
        var entries = Arrays.stream(configured.split(",", -1)).map(String::trim).toList();
        if (entries.contains("")) {
            throw new IllegalArgumentException("IAP_AUDIENCE must not contain empty backend audience entries");
        }
        return Set.copyOf(entries);
    }

    public Caller authenticate(String assertion) {
        if (audiences.isEmpty() || assertion == null || assertion.isBlank()) {
            throw unauthorized();
        }
        try {
            JWTClaimsSet claims = processor.process(assertion, null);
            String subject = claims.getStringClaim("sub");
            Date issuedAt = claims.getIssueTime();
            Date expiration = claims.getExpirationTime();
            if (subject == null || subject.isBlank() || issuedAt == null || expiration == null
                || issuedAt.toInstant().isAfter(Instant.now().plusSeconds(CLOCK_SKEW_SECONDS))
                || !expiration.after(issuedAt)
                || expiration.toInstant().isAfter(issuedAt.toInstant().plusSeconds(MAX_TOKEN_AGE_SECONDS))) {
                throw unauthorized();
            }
            return new Caller(subject, adminSubjects.contains(subject));
        } catch (BadJOSEException | JOSEException | ParseException e) {
            throw unauthorized();
        }
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    public record Caller(String subject, boolean admin) {
    }
}
