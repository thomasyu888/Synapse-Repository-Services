package org.sagebionetworks.identity.jwt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;

public class LoginTokenVerifierTest {

	static final Instant NOW = Instant.parse("2026-11-13T12:00:00Z");

	TestTokens tokens;
	LoginTokenVerifier verifier;

	@BeforeEach
	public void before() {
		tokens = new TestTokens();
		LoginTokenPolicy policy = new LoginTokenPolicy(TestTokens.ISSUER, "identity-broker",
				Set.of("identity-broker-web", "identity-broker-sdk", "synapse-web", "pipeline-demo"), Set.of("pipeline-demo"),
				Duration.ofSeconds(30));
		verifier = new LoginTokenVerifier(policy, tokens.keySource(), Clock.fixed(NOW, ZoneOffset.UTC));
	}

	Map<String, Object> good() {
		return TestTokens.claims("kc-user-1", NOW.plusSeconds(300));
	}

	LoginTokenException refused(String token) {
		return assertThrows(LoginTokenException.class, () -> verifier.verify(token));
	}

	@Test
	public void testValid() {
		LoginClaims c = verifier.verifyAuthorizationHeader("Bearer " + tokens.sign(good()));
		assertEquals("kc-user-1", c.subject());
		assertEquals("identity-broker-sdk", c.clientId());
		assertTrue(c.emailVerified());
		assertFalse(c.serviceAccount());
	}

	@Test
	public void testMissingToken() {
		assertEquals(LoginTokenException.MISSING_TOKEN,
				assertThrows(LoginTokenException.class, () -> verifier.verifyAuthorizationHeader(null)).getCode());
		assertEquals(LoginTokenException.MISSING_TOKEN,
				assertThrows(LoginTokenException.class, () -> verifier.verifyAuthorizationHeader("Basic abc")).getCode());
	}

	@Test
	public void testBadSignature() {
		// Same kid, different key: what a forger without the login service's key would send.
		String forged = TestTokens.sign(good(), TestTokens.newKeyPair(), TestTokens.KID);
		LoginTokenException e = refused(forged);
		assertEquals(LoginTokenException.INVALID_TOKEN, e.getCode());
		assertEquals(401, e.getHttpStatus());
	}

	@Test
	public void testTamperedPayload() {
		String[] parts = tokens.sign(good()).split("\\.");
		String other = tokens.sign(TestTokens.claims("kc-user-2", NOW.plusSeconds(300))).split("\\.")[1];
		assertEquals(LoginTokenException.INVALID_TOKEN, refused(parts[0] + "." + other + "." + parts[2]).getCode());
	}

	@Test
	public void testUnknownKeyId() {
		String t = TestTokens.sign(good(), tokens.keyPair, "other-kid");
		assertEquals(LoginTokenException.INVALID_TOKEN, refused(t).getCode());
	}

	@Test
	public void testHmacTokenRefused() {
		// alg confusion: an HS256 token keyed with anything must not pass.
		String t = Jwts.builder().setHeaderParam("kid", TestTokens.KID).setClaims(good())
				.signWith(new SecretKeySpec("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8),
						"HmacSHA256"), SignatureAlgorithm.HS256)
				.compact();
		assertEquals(LoginTokenException.INVALID_TOKEN, refused(t).getCode());
	}

	@Test
	public void testUnsignedTokenRefused() {
		String t = Jwts.builder().setClaims(good()).compact();
		assertEquals(LoginTokenException.INVALID_TOKEN, refused(t).getCode());
	}

	@Test
	public void testWrongIssuer() {
		Map<String, Object> c = good();
		c.put("iss", "http://127.0.0.1:8180/realms/mock-google");
		LoginTokenException e = refused(tokens.sign(c));
		assertEquals(LoginTokenException.WRONG_ISSUER, e.getCode());
		assertEquals("kc-user-1", e.getSubject());
	}

	@Test
	public void testWrongAudience() {
		// A token issued to Synapse's own client, without the broker audience.
		Map<String, Object> c = good();
		c.put("aud", "account");
		assertEquals(LoginTokenException.WRONG_AUDIENCE, refused(tokens.sign(c)).getCode());
	}

	@Test
	public void testAudienceAsString() {
		Map<String, Object> c = good();
		c.put("aud", "identity-broker");
		assertEquals("kc-user-1", verifier.verify(tokens.sign(c)).subject());
	}

	@Test
	public void testWrongClient() {
		Map<String, Object> c = good();
		c.put("azp", "synapse-sandbox");
		assertEquals(LoginTokenException.WRONG_CLIENT, refused(tokens.sign(c)).getCode());
	}

	@Test
	public void testDirectLoginAccessToken() {
		// The access token of Synapse's direct sign-in client, which the sign-in page keeps for the broker.
		Map<String, Object> c = good();
		c.put("azp", "synapse-web");
		c.put("aud", "identity-broker");
		LoginClaims claims = verifier.verify(tokens.sign(c));
		assertEquals("synapse-web", claims.clientId());
		assertTrue(claims.emailVerified());
	}

	@Test
	public void testDirectLoginIdTokenRefused() {
		// The ID token the same sign-in hands to Synapse: never a login token for the broker.
		Map<String, Object> c = good();
		c.put("typ", "ID");
		c.put("aud", "synapse-web");
		c.put("azp", "synapse-web");
		assertEquals(LoginTokenException.INVALID_TOKEN, refused(tokens.sign(c)).getCode());
	}

	@Test
	public void testDirectLoginIdTokenWithBrokerAudienceRefused() {
		Map<String, Object> c = good();
		c.put("typ", "ID");
		c.put("aud", List.of("synapse-web", "identity-broker"));
		c.put("azp", "synapse-web");
		assertEquals(LoginTokenException.INVALID_TOKEN, refused(tokens.sign(c)).getCode());
	}

	@Test
	public void testCognitoIdTokenRefused() {
		Map<String, Object> c = good();
		c.remove("typ");
		c.remove("azp");
		c.put("client_id", "synapse-web");
		c.put("token_use", "id");
		assertEquals(LoginTokenException.INVALID_TOKEN, refused(tokens.sign(c)).getCode());
	}

	@Test
	public void testMissingClient() {
		Map<String, Object> c = good();
		c.remove("azp");
		assertEquals(LoginTokenException.WRONG_CLIENT, refused(tokens.sign(c)).getCode());
	}

	@Test
	public void testCognitoClientIdClaim() {
		Map<String, Object> c = good();
		c.remove("azp");
		c.remove("typ");
		c.put("client_id", "identity-broker-web");
		c.put("token_use", "access");
		assertEquals("identity-broker-web", verifier.verify(tokens.sign(c)).clientId());
	}

	@Test
	public void testIdTokenRefused() {
		Map<String, Object> c = good();
		c.put("typ", "ID");
		assertEquals(LoginTokenException.INVALID_TOKEN, refused(tokens.sign(c)).getCode());
	}

	@Test
	public void testExpired() {
		String t = tokens.sign(TestTokens.claims("kc-user-1", NOW.minusSeconds(31)));
		assertEquals(LoginTokenException.TOKEN_EXPIRED, refused(t).getCode());
	}

	@Test
	public void testWithinClockSkew() {
		String t = tokens.sign(TestTokens.claims("kc-user-1", NOW.minusSeconds(10)));
		assertEquals("kc-user-1", verifier.verify(t).subject());
	}

	@Test
	public void testNoExpiry() {
		Map<String, Object> c = good();
		c.remove("exp");
		assertEquals(LoginTokenException.INVALID_TOKEN, refused(tokens.sign(c)).getCode());
	}

	@Test
	public void testEmailUnverified() {
		// A migrated legacy user who has not entered the emailed code yet.
		Map<String, Object> c = good();
		c.put("email_verified", false);
		LoginTokenException e = refused(tokens.sign(c));
		assertEquals(LoginTokenException.EMAIL_NOT_VERIFIED, e.getCode());
		assertEquals(403, e.getHttpStatus());
	}

	@Test
	public void testEmailVerifiedMissing() {
		Map<String, Object> c = good();
		c.remove("email_verified");
		assertEquals(LoginTokenException.EMAIL_NOT_VERIFIED, refused(tokens.sign(c)).getCode());
	}

	@Test
	public void testServiceAccountExemptFromEmail() {
		Map<String, Object> c = good();
		c.put("azp", "pipeline-demo");
		c.put("email_verified", false);
		c.remove("email");
		LoginClaims claims = verifier.verify(tokens.sign(c));
		assertTrue(claims.serviceAccount());
		assertFalse(claims.emailVerified());
	}

	@Test
	public void testGarbage() {
		assertEquals(LoginTokenException.INVALID_TOKEN, refused("not-a-jwt").getCode());
	}
}
