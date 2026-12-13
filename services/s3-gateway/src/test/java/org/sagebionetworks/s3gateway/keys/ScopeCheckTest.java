package org.sagebionetworks.s3gateway.keys;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Base64;
import java.util.List;
import java.util.Optional;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;

public class ScopeCheckTest {

	private static final String CANNOT_READ = "The gateway cannot read this token's scopes. " + ScopeCheck.HOW_TO;

	@Test
	public void testRefusalWithViewAndDownload() {
		// call under test
		Optional<String> refusal = ScopeCheck.refusal(token("view", "download"));

		assertEquals(Optional.empty(), refusal);
	}

	@Test
	public void testRefusalWithViewOnly() {
		// call under test
		Optional<String> refusal = ScopeCheck.refusal(token("view"));

		assertEquals(Optional.empty(), refusal);
	}

	@Test
	public void testRefusalWithModify() {
		// call under test
		Optional<String> refusal = ScopeCheck.refusal(token("view", "download", "modify"));

		assertEquals(Optional.of("This token also has the scopes modify. " + ScopeCheck.HOW_TO), refusal);
	}

	@Test
	public void testRefusalWithSignInSessionToken() {
		// the scopes of the token Synapse's sign-in gives
		String token = token("openid", "email", "profile", "ga4gh_passport_v1", "view", "download", "modify",
				"authorize", "offline_access");

		// call under test
		Optional<String> refusal = ScopeCheck.refusal(token);

		assertEquals(Optional.of("This token also has the scopes openid, email, profile, ga4gh_passport_v1, modify,"
				+ " authorize, offline_access. " + ScopeCheck.HOW_TO), refusal);
	}

	@Test
	public void testRefusalWithNoScopes() {
		// call under test
		Optional<String> refusal = ScopeCheck.refusal(token());

		// a token that may do nothing becomes a key that can do nothing
		assertEquals(Optional.empty(), refusal);
	}

	@Test
	public void testRefusalWithClaimsUnreadable() {
		for (String token : List.of("not-a-jwt", "a.b", "a.b.c.d", "header.!!!.signature",
				"header." + encode("not json") + ".signature",
				jwt(new JSONObject().put("sub", "3350396")),
				jwt(new JSONObject().put("access", new JSONObject())),
				jwt(new JSONObject().put("access", new JSONObject().put("scope", "view download"))),
				jwt(new JSONObject().put("access", new JSONObject().put("scope", List.of("view", 7)))))) {

			// call under test
			Optional<String> refusal = ScopeCheck.refusal(token);

			assertEquals(Optional.of(CANNOT_READ), refusal, token);
		}
	}

	@Test
	public void testRefusalWithNull() {
		// call under test
		Optional<String> refusal = ScopeCheck.refusal(null);

		assertEquals(Optional.of(CANNOT_READ), refusal);
	}

	/** A token shaped like Synapse's: a JWT whose claim access.scope lists the scopes. */
	static String token(String... scopes) {
		return jwt(new JSONObject().put("sub", "3350396").put("token_type", "PERSONAL_ACCESS_TOKEN")
				.put("access", new JSONObject().put("scope", List.of(scopes))));
	}

	private static String jwt(JSONObject claims) {
		return encode("{\"alg\":\"RS256\"}") + "." + encode(claims.toString()) + "." + encode("signature");
	}

	private static String encode(String text) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(UTF_8));
	}
}
