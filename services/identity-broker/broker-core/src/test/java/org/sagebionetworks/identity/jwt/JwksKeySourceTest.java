package org.sagebionetworks.identity.jwt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.http.JsonHttp;

public class JwksKeySourceTest {

	static String b64(byte[] b) {
		// JWKS integers are unsigned big-endian, no leading zero byte
		if (b.length > 1 && b[0] == 0) {
			b = java.util.Arrays.copyOfRange(b, 1, b.length);
		}
		return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
	}

	static String jwks(RSAPublicKey key, String kid) {
		return "{\"keys\":[{\"kid\":\"" + kid + "\",\"kty\":\"RSA\",\"alg\":\"RS256\",\"use\":\"sig\",\"n\":\""
				+ b64(key.getModulus().toByteArray()) + "\",\"e\":\"" + b64(key.getPublicExponent().toByteArray())
				+ "\"},{\"kid\":\"enc\",\"kty\":\"RSA\",\"use\":\"enc\",\"n\":\"AQAB\",\"e\":\"AQAB\"}]}";
	}

	@Test
	public void testParseAndRefreshOnUnknownKid() {
		RSAPublicKey key = (RSAPublicKey) TestTokens.newKeyPair().getPublic();
		JsonHttp http = mock(JsonHttp.class);
		when(http.getJson(eq("http://kc/certs"), any())).thenReturn(new JsonHttp.Response(200, jwks(key, "k1"), Map.of()));
		Clock clock = Clock.fixed(Instant.parse("2026-11-13T12:00:00Z"), ZoneOffset.UTC);
		JwksKeySource source = new JwksKeySource(http, "http://kc/certs", clock, Duration.ofSeconds(30));

		RSAPublicKey found = source.getKey("k1");
		assertNotNull(found);
		assertEquals(key.getModulus(), found.getModulus());
		// The encryption key is not a signing key.
		assertNull(source.getKey("enc"));
		// Unknown kids do not refetch again within the interval.
		assertNull(source.getKey("k2"));
		verify(http, times(1)).getJson(eq("http://kc/certs"), any());
	}
}
