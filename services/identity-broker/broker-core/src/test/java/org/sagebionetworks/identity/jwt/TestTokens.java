package org.sagebionetworks.identity.jwt;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;

/** Signs test tokens shaped like Keycloak access tokens. */
public class TestTokens {

	public static final String ISSUER = "http://127.0.0.1:8180/realms/synapse-id";
	public static final String KID = "test-kid";

	public final KeyPair keyPair;

	public TestTokens() {
		this.keyPair = newKeyPair();
	}

	public static KeyPair newKeyPair() {
		try {
			KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
			g.initialize(2048);
			return g.generateKeyPair();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	public PublicKeySource keySource() {
		return kid -> KID.equals(kid) ? (RSAPublicKey) keyPair.getPublic() : null;
	}

	/** Claims of a good token for subject {@code sub}, expiring at {@code exp}. */
	public static Map<String, Object> claims(String sub, Instant exp) {
		Map<String, Object> c = new HashMap<>();
		c.put("iss", ISSUER);
		c.put("sub", sub);
		c.put("aud", List.of("identity-broker", "account"));
		c.put("azp", "identity-broker-sdk");
		c.put("typ", "Bearer");
		c.put("email", sub + "@example.org");
		c.put("email_verified", true);
		c.put("preferred_username", sub);
		c.put("exp", Date.from(exp));
		c.put("iat", Date.from(exp.minusSeconds(300)));
		return c;
	}

	public String sign(Map<String, Object> claims) {
		return sign(claims, keyPair, KID);
	}

	public static String sign(Map<String, Object> claims, KeyPair keys, String kid) {
		Map<String, Object> c = new HashMap<>(claims);
		Object exp = c.remove("exp");
		Object iat = c.remove("iat");
		var b = Jwts.builder().setHeaderParam("kid", kid).setClaims(c);
		if (exp != null) {
			b.setExpiration((Date) exp);
		}
		if (iat != null) {
			b.setIssuedAt((Date) iat);
		}
		return b.signWith(keys.getPrivate(), SignatureAlgorithm.RS256).compact();
	}
}
