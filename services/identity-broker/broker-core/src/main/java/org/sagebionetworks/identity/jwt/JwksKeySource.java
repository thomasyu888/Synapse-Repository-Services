package org.sagebionetworks.identity.jwt;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import org.sagebionetworks.identity.http.JsonHttp;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Fetches the login service's JWKS and caches its RSA signing keys. An unknown
 * key id triggers a refetch (key rotation), at most once per
 * {@code minRefreshInterval}.
 */
public class JwksKeySource implements PublicKeySource {

	private static final Logger LOG = System.getLogger(JwksKeySource.class.getName());

	private final JsonHttp http;
	private final String jwksUrl;
	private final Clock clock;
	private final Duration minRefreshInterval;

	private Map<String, RSAPublicKey> keys = Map.of();
	private Instant lastFetch = Instant.EPOCH;

	public JwksKeySource(JsonHttp http, String jwksUrl, Clock clock, Duration minRefreshInterval) {
		this.http = http;
		this.jwksUrl = jwksUrl;
		this.clock = clock;
		this.minRefreshInterval = minRefreshInterval;
	}

	@Override
	public synchronized RSAPublicKey getKey(String keyId) {
		RSAPublicKey key = keys.get(keyId);
		if (key == null && Duration.between(lastFetch, clock.instant()).compareTo(minRefreshInterval) >= 0) {
			refresh();
			key = keys.get(keyId);
		}
		return key;
	}

	private void refresh() {
		lastFetch = clock.instant();
		try {
			JsonHttp.Response r = http.getJson(jwksUrl, null);
			if (!r.isSuccess()) {
				LOG.log(Level.WARNING, "JWKS {0} answered {1}", jwksUrl, r.status());
				return;
			}
			keys = parse(r.json());
		} catch (RuntimeException e) {
			LOG.log(Level.WARNING, "JWKS {0} failed: {1}", jwksUrl, e.getMessage());
		}
	}

	/** RSA signature keys of a JWKS document, by kid. */
	public static Map<String, RSAPublicKey> parse(JsonNode jwks) {
		Map<String, RSAPublicKey> result = new HashMap<>();
		for (JsonNode k : jwks.path("keys")) {
			if (!"RSA".equals(k.path("kty").asText()) || !k.hasNonNull("kid") || !k.hasNonNull("n")
					|| !k.hasNonNull("e")) {
				continue;
			}
			if (k.hasNonNull("use") && !"sig".equals(k.get("use").asText())) {
				continue;
			}
			result.put(k.get("kid").asText(), rsaKey(k.get("n").asText(), k.get("e").asText()));
		}
		return Map.copyOf(result);
	}

	public static RSAPublicKey rsaKey(String n, String e) {
		try {
			BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(n));
			BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(e));
			return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
		} catch (Exception ex) {
			throw new IllegalArgumentException("Bad RSA JWK", ex);
		}
	}
}
