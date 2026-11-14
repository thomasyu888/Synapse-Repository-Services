package org.sagebionetworks.repo.manager.oauth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.spec.SecretKeySpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.StackConfiguration;
import org.sagebionetworks.repo.model.UnauthenticatedException;
import org.sagebionetworks.repo.model.oauth.JsonWebKey;
import org.sagebionetworks.repo.model.oauth.JsonWebKeyRSA;
import org.sagebionetworks.repo.model.oauth.JsonWebKeySet;
import org.sagebionetworks.repo.web.TemporarilyUnavailableException;
import org.sagebionetworks.simpleHttpClient.SimpleHttpClient;
import org.sagebionetworks.simpleHttpClient.SimpleHttpRequest;
import org.sagebionetworks.simpleHttpClient.SimpleHttpResponse;
import org.sagebionetworks.util.Clock;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;

@ExtendWith(MockitoExtension.class)
public class SageBioIdTokenVerifierTest {

	private static final String DISCOVERY_URI = "http://keycloak:8080/realms/synapse-id/.well-known/openid-configuration";
	private static final String ISSUER = "http://127.0.0.1:8180/realms/synapse-id";
	private static final String JWKS_URI = "http://keycloak:8080/realms/synapse-id/protocol/openid-connect/certs";
	private static final String DIRECT_CLIENT = "synapse-web";
	private static final String KEY_ID = "kc-signing-key-1";
	private static final String ROTATED_KEY_ID = "kc-signing-key-2";
	private static final String SUBJECT = "0f4c1d6e-6a2b-4c8e-9d11-5b0f3e2a7c90";
	private static final String EMAIL = "researcher@sandbox.example.org";
	/** The verifier's clock, which only paces fetching the provider's keys. */
	private static final long NOW_MS = 1_794_000_000_000L;

	private static KeyPair providerKey;
	private static KeyPair rotatedProviderKey;
	private static KeyPair attackerKey;

	@Mock
	private StackConfiguration mockConfig;
	@Mock
	private SimpleHttpClient mockHttpClient;
	@Mock
	private Clock mockClock;

	private SageBioIdTokenVerifier verifier;

	@BeforeAll
	public static void generateKeys() throws NoSuchAlgorithmException {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(2048);
		providerKey = generator.generateKeyPair();
		rotatedProviderKey = generator.generateKeyPair();
		attackerKey = generator.generateKeyPair();
	}

	@BeforeEach
	public void before() {
		when(mockConfig.getOAuth2SageBioDiscoveryDocument()).thenReturn(DISCOVERY_URI);
		when(mockConfig.getOAuth2SageBioDirectClientId()).thenReturn(DIRECT_CLIENT);
		verifier = new SageBioIdTokenVerifier(mockConfig, mockHttpClient, mockClock);
	}

	/** The claims of an ID token Keycloak issues to the direct sign-in client for a verified user. */
	private static Map<String, Object> idTokenClaims() {
		Map<String, Object> claims = new LinkedHashMap<>();
		// The signature check reads the system clock: these tokens must not expire while the tests run.
		long nowSeconds = System.currentTimeMillis() / 1000;
		claims.put("exp", nowSeconds + 300);
		claims.put("iat", nowSeconds);
		claims.put("iss", ISSUER);
		claims.put("aud", DIRECT_CLIENT);
		claims.put("sub", SUBJECT);
		claims.put("typ", "ID");
		claims.put("azp", DIRECT_CLIENT);
		claims.put("email", EMAIL);
		claims.put("email_verified", true);
		claims.put("given_name", "Rae");
		claims.put("family_name", "Searcher");
		claims.put("synapse_user_id", "3350001");
		return claims;
	}

	private static String sign(Map<String, Object> claims, KeyPair key, String keyId) {
		return Jwts.builder().setHeaderParam("kid", keyId).setClaims(claims)
				.signWith(key.getPrivate(), SignatureAlgorithm.RS256).compact();
	}

	private static String sign(Map<String, Object> claims) {
		return sign(claims, providerKey, KEY_ID);
	}

	private static String base64Url(String json) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
	}

	private static String unsignedBigEndian(BigInteger value) {
		byte[] bytes = value.toByteArray();
		if (bytes[0] == 0) {
			bytes = Arrays.copyOfRange(bytes, 1, bytes.length);
		}
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static JSONObject jwk(KeyPair key, String keyId, String use, String algorithm) {
		RSAPublicKey publicKey = (RSAPublicKey) key.getPublic();
		JSONObject jwk = new JSONObject().put("kid", keyId).put("kty", "RSA")
				.put("n", unsignedBigEndian(publicKey.getModulus()))
				.put("e", unsignedBigEndian(publicKey.getPublicExponent()));
		if (use != null) {
			jwk.put("use", use);
		}
		if (algorithm != null) {
			jwk.put("alg", algorithm);
		}
		return jwk;
	}

	private static SimpleHttpRequest request(String uri) {
		SimpleHttpRequest request = new SimpleHttpRequest();
		request.setUri(uri);
		return request;
	}

	private static SimpleHttpResponse ok(JSONObject body) {
		SimpleHttpResponse response = mock(SimpleHttpResponse.class);
		when(response.getStatusCode()).thenReturn(200);
		when(response.getContent()).thenReturn(body.toString());
		return response;
	}

	private void stubDiscoveryDocument() throws IOException {
		SimpleHttpResponse discovery = ok(new JSONObject().put("issuer", ISSUER).put("jwks_uri", JWKS_URI)
				.put("authorization_endpoint", ISSUER + "/protocol/openid-connect/auth"));
		when(mockHttpClient.get(request(DISCOVERY_URI))).thenReturn(discovery);
	}

	/** The provider's keys as Keycloak publishes them: an RSA signing key and an RSA encryption key. */
	private void stubProvider(KeyPair... signingKeys) throws IOException {
		stubDiscoveryDocument();
		JSONArray keys = new JSONArray();
		for (int i = 0; i < signingKeys.length; i++) {
			keys.put(jwk(signingKeys[i], i == 0 ? KEY_ID : ROTATED_KEY_ID, "sig", "RS256"));
		}
		keys.put(jwk(rotatedProviderKey, "kc-encryption-key", "enc", "RSA-OAEP"));
		SimpleHttpResponse jwks = ok(new JSONObject().put("keys", keys));
		when(mockHttpClient.get(request(JWKS_URI))).thenReturn(jwks);
		when(mockClock.currentTimeMillis()).thenReturn(NOW_MS);
	}

	private void stubProvider() throws IOException {
		stubProvider(providerKey);
	}

	private UnauthenticatedException assertRefused(String token) {
		// call under test
		return assertThrows(UnauthenticatedException.class, () -> verifier.verifyIdToken(token));
	}

	@Test
	public void testVerifyIdToken() throws IOException {
		stubProvider();

		// call under test
		ProvidedUserInfo result = verifier.verifyIdToken(sign(idTokenClaims()));

		ProvidedUserInfo expected = new ProvidedUserInfo();
		expected.setSubject(SUBJECT);
		expected.setEmail(EMAIL);
		expected.setEmailVerified("true");
		expected.setUsersVerifiedEmail(EMAIL);
		expected.setFirstName("Rae");
		expected.setLastName("Searcher");
		assertEquals(expected, result);
	}

	@Test
	public void testVerifyIdTokenWithUnverifiedEmail() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.put("email_verified", false);
		claims.remove("given_name");
		claims.remove("family_name");

		// call under test
		ProvidedUserInfo result = verifier.verifyIdToken(sign(claims));

		ProvidedUserInfo expected = new ProvidedUserInfo();
		expected.setSubject(SUBJECT);
		expected.setEmail(EMAIL);
		expected.setEmailVerified("false");
		assertEquals(expected, result);
	}

	@Test
	public void testVerifyIdTokenWithCognitoIdToken() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.remove("typ");
		claims.remove("azp");
		claims.put("token_use", "id");
		claims.put("email_verified", "true");
		claims.put("aud", List.of(DIRECT_CLIENT));

		// call under test
		ProvidedUserInfo result = verifier.verifyIdToken(sign(claims));

		assertEquals(SUBJECT, result.getSubject());
		assertEquals(EMAIL, result.getUsersVerifiedEmail());
	}

	@Test
	public void testVerifyIdTokenFetchesKeysOnce() throws IOException {
		stubProvider();
		verifier.verifyIdToken(sign(idTokenClaims()));

		// call under test
		verifier.verifyIdToken(sign(idTokenClaims()));

		verify(mockHttpClient, times(1)).get(request(DISCOVERY_URI));
		verify(mockHttpClient, times(1)).get(request(JWKS_URI));
	}

	@Test
	public void testVerifyIdTokenWithDirectSignInOff() {
		when(mockConfig.getOAuth2SageBioDirectClientId()).thenReturn(" ");
		verifier = new SageBioIdTokenVerifier(mockConfig, mockHttpClient, mockClock);

		UnauthenticatedException e = assertRefused(sign(idTokenClaims()));

		assertEquals("Signing in with a SAGE_BIONETWORKS ID token is not enabled.", e.getMessage());
		verifyNoInteractions(mockHttpClient);
	}

	@Test
	public void testVerifyIdTokenWithNoToken() {
		// call under test
		assertThrows(IllegalArgumentException.class, () -> verifier.verifyIdToken(" "));

		verifyNoInteractions(mockHttpClient);
	}

	@Test
	public void testVerifyIdTokenWithAlteredClaims() throws IOException {
		stubProvider();
		String[] parts = sign(idTokenClaims()).split("\\.");
		Map<String, Object> altered = idTokenClaims();
		altered.put("email", "someone-else@sandbox.example.org");
		String token = parts[0] + "." + base64Url(new JSONObject(altered).toString()) + "." + parts[2];

		assertRefused(token);
	}

	@Test
	public void testVerifyIdTokenWithForgedSignature() throws IOException {
		stubProvider();

		// Signed with a key of the attacker's, naming the provider's key id.
		assertRefused(sign(idTokenClaims(), attackerKey, KEY_ID));
	}

	@Test
	public void testVerifyIdTokenWithHmacSignature() {
		byte[] secret = new byte[64];
		String token = Jwts.builder().setHeaderParam("kid", KEY_ID).setClaims(idTokenClaims())
				.signWith(new SecretKeySpec(secret, "HmacSHA256"), SignatureAlgorithm.HS256).compact();

		UnauthenticatedException e = assertRefused(token);

		assertEquals("The ID token must be signed with RS256.", e.getMessage());
		verifyNoInteractions(mockHttpClient);
	}

	@Test
	public void testVerifyIdTokenWithAlgorithmNone() {
		String header = base64Url("{\"alg\":\"none\",\"kid\":\"" + KEY_ID + "\"}");
		String payload = base64Url(new JSONObject(idTokenClaims()).toString());

		assertRefused(header + "." + payload + ".");
		assertRefused(header + "." + payload + ".c2lnbmF0dXJl");
		verifyNoInteractions(mockHttpClient);
	}

	@Test
	public void testVerifyIdTokenWithNoKeyId() {
		String token = Jwts.builder().setClaims(idTokenClaims()).signWith(providerKey.getPrivate(), SignatureAlgorithm.RS256)
				.compact();

		UnauthenticatedException e = assertRefused(token);

		assertEquals("The ID token names no signing key.", e.getMessage());
		verifyNoInteractions(mockHttpClient);
	}

	@Test
	public void testVerifyIdTokenWithGarbage() {
		assertRefused("not-a-jwt");
		assertRefused("a.b.c");
		verifyNoInteractions(mockHttpClient);
	}

	@Test
	public void testVerifyIdTokenWithUnknownKeyIdRefetchesAtMostEvery30Seconds() throws IOException {
		stubProvider();
		String token = sign(idTokenClaims(), providerKey, "unknown-key");
		assertRefused(token);
		when(mockClock.currentTimeMillis()).thenReturn(NOW_MS + SageBioIdTokenVerifier.MIN_KEY_REFRESH_INTERVAL_MS - 1);

		assertRefused(token);

		verify(mockHttpClient, times(1)).get(request(JWKS_URI));

		when(mockClock.currentTimeMillis()).thenReturn(NOW_MS + SageBioIdTokenVerifier.MIN_KEY_REFRESH_INTERVAL_MS);

		assertRefused(token);

		verify(mockHttpClient, times(2)).get(request(JWKS_URI));
	}

	@Test
	public void testVerifyIdTokenWithRotatedKey() throws IOException {
		stubDiscoveryDocument();
		SimpleHttpResponse before = ok(new JSONObject().put("keys", new JSONArray().put(jwk(providerKey, KEY_ID, "sig", "RS256"))));
		SimpleHttpResponse after = ok(new JSONObject().put("keys", new JSONArray().put(jwk(providerKey, KEY_ID, "sig", "RS256"))
				.put(jwk(rotatedProviderKey, ROTATED_KEY_ID, "sig", "RS256"))));
		when(mockHttpClient.get(request(JWKS_URI))).thenReturn(before, after);
		when(mockClock.currentTimeMillis()).thenReturn(NOW_MS, NOW_MS + SageBioIdTokenVerifier.MIN_KEY_REFRESH_INTERVAL_MS);
		verifier.verifyIdToken(sign(idTokenClaims()));

		// call under test
		ProvidedUserInfo result = verifier.verifyIdToken(sign(idTokenClaims(), rotatedProviderKey, ROTATED_KEY_ID));

		assertEquals(SUBJECT, result.getSubject());
		verify(mockHttpClient, times(2)).get(request(JWKS_URI));
	}

	@Test
	public void testVerifyIdTokenWithEncryptionKeyId() throws IOException {
		stubProvider();

		// The provider's encryption key never verifies a signature.
		assertRefused(sign(idTokenClaims(), rotatedProviderKey, "kc-encryption-key"));
	}

	@Test
	public void testVerifyIdTokenWithOtherIssuer() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.put("iss", "http://127.0.0.1:8180/realms/mock-google");

		UnauthenticatedException e = assertRefused(sign(claims));

		assertEquals("The ID token was not issued by SAGE_BIONETWORKS.", e.getMessage());
	}

	@Test
	public void testVerifyIdTokenWithOtherClientsAudience() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.put("aud", "synapse-sandbox");
		claims.put("azp", "synapse-sandbox");

		UnauthenticatedException e = assertRefused(sign(claims));

		assertEquals("The ID token was not issued to synapse-web.", e.getMessage());
	}

	@Test
	public void testVerifyIdTokenWithAudienceOfSeveral() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.put("aud", List.of(DIRECT_CLIENT, "identity-broker"));

		assertRefused(sign(claims));
	}

	@Test
	public void testVerifyIdTokenWithNoAudience() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.remove("aud");

		assertRefused(sign(claims));
	}

	@Test
	public void testVerifyIdTokenWithOtherAuthorizedParty() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.put("azp", "identity-broker-web");

		UnauthenticatedException e = assertRefused(sign(claims));

		assertEquals("The ID token was not issued to synapse-web.", e.getMessage());
	}

	@Test
	public void testVerifyIdTokenWithBrokerAccessToken() throws IOException {
		stubProvider();
		// The direct sign-in client's access token: for the broker, not an ID token.
		Map<String, Object> claims = idTokenClaims();
		claims.put("typ", "Bearer");
		claims.put("aud", List.of("identity-broker", "account"));

		UnauthenticatedException e = assertRefused(sign(claims));

		assertEquals("The ID token was not issued to synapse-web.", e.getMessage());
	}

	@Test
	public void testVerifyIdTokenWithBearerType() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.put("typ", "Bearer");

		UnauthenticatedException e = assertRefused(sign(claims));

		assertEquals("The token is not an ID token.", e.getMessage());
	}

	@Test
	public void testVerifyIdTokenWithCognitoAccessToken() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.remove("typ");
		claims.put("token_use", "access");

		UnauthenticatedException e = assertRefused(sign(claims));

		assertEquals("The token is not an ID token.", e.getMessage());
	}

	@Test
	public void testVerifyIdTokenWithNoTokenType() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.remove("typ");

		UnauthenticatedException e = assertRefused(sign(claims));

		assertEquals("The token is not an ID token.", e.getMessage());
	}

	@Test
	public void testVerifyIdTokenWithExpiredToken() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.put("exp", System.currentTimeMillis() / 1000 - 60);

		assertRefused(sign(claims));
	}

	@Test
	public void testVerifyIdTokenWithNoExpiry() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.remove("exp");

		UnauthenticatedException e = assertRefused(sign(claims));

		assertEquals("The ID token has no expiry.", e.getMessage());
	}

	@Test
	public void testVerifyIdTokenWithNoSubject() throws IOException {
		stubProvider();
		Map<String, Object> claims = idTokenClaims();
		claims.remove("sub");

		UnauthenticatedException e = assertRefused(sign(claims));

		assertEquals("The ID token has no subject.", e.getMessage());
	}

	@Test
	public void testVerifyIdTokenWithSigningKeysUnavailable() throws IOException {
		stubDiscoveryDocument();
		SimpleHttpResponse error = mock(SimpleHttpResponse.class);
		when(error.getStatusCode()).thenReturn(503);
		when(mockHttpClient.get(request(JWKS_URI))).thenReturn(error);
		when(mockClock.currentTimeMillis()).thenReturn(NOW_MS);

		// call under test
		assertThrows(TemporarilyUnavailableException.class, () -> verifier.verifyIdToken(sign(idTokenClaims())));
	}

	@Test
	public void testVerifyIdTokenWithDiscoveryDocumentUnavailable() throws IOException {
		when(mockHttpClient.get(request(DISCOVERY_URI))).thenThrow(new IOException("connection refused"));
		when(mockClock.currentTimeMillis()).thenReturn(NOW_MS);

		// call under test
		assertThrows(TemporarilyUnavailableException.class, () -> verifier.verifyIdToken(sign(idTokenClaims())));

		verify(mockHttpClient, never()).get(request(JWKS_URI));
	}

	@Test
	public void testVerifyIdTokenKeepsKeysWhenRefreshFails() throws IOException {
		stubDiscoveryDocument();
		SimpleHttpResponse keys = ok(new JSONObject().put("keys", new JSONArray().put(jwk(providerKey, KEY_ID, "sig", "RS256"))));
		SimpleHttpResponse error = mock(SimpleHttpResponse.class);
		when(error.getStatusCode()).thenReturn(500);
		when(mockHttpClient.get(request(JWKS_URI))).thenReturn(keys, error);
		when(mockClock.currentTimeMillis()).thenReturn(NOW_MS, NOW_MS + SageBioIdTokenVerifier.MIN_KEY_REFRESH_INTERVAL_MS);
		verifier.verifyIdToken(sign(idTokenClaims()));

		// A token naming an unknown key: the refresh fails, the known keys stay and the token is refused.
		assertRefused(sign(idTokenClaims(), rotatedProviderKey, ROTATED_KEY_ID));

		// call under test
		assertEquals(SUBJECT, verifier.verifyIdToken(sign(idTokenClaims())).getSubject());
	}

	@Test
	public void testParseSigningKeys() {
		JSONObject jwks = new JSONObject().put("keys", new JSONArray()
				.put(jwk(providerKey, KEY_ID, "sig", "RS256"))
				.put(jwk(rotatedProviderKey, ROTATED_KEY_ID, null, null))
				.put(jwk(rotatedProviderKey, "encryption", "enc", "RSA-OAEP"))
				.put(jwk(rotatedProviderKey, "pss", "sig", "PS256"))
				.put(new JSONObject().put("kid", "ec").put("kty", "EC").put("crv", "P-256").put("x", "x").put("y", "y")));

		// call under test
		JsonWebKeySet result = SageBioIdTokenVerifier.parseSigningKeys(jwks);

		RSAPublicKey first = (RSAPublicKey) providerKey.getPublic();
		RSAPublicKey second = (RSAPublicKey) rotatedProviderKey.getPublic();
		List<JsonWebKey> expected = List.of(
				new JsonWebKeyRSA().setKid(KEY_ID).setKty("RSA").setUse("sig").setN(unsignedBigEndian(first.getModulus()))
						.setE(unsignedBigEndian(first.getPublicExponent())),
				new JsonWebKeyRSA().setKid(ROTATED_KEY_ID).setKty("RSA").setUse("sig")
						.setN(unsignedBigEndian(second.getModulus())).setE(unsignedBigEndian(second.getPublicExponent())));
		assertEquals(expected, result.getKeys());
	}
}
