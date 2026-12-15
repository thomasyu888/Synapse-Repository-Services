package org.sagebionetworks.s3gateway.keys;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;

public class TokenCheckTest {

	private static final String LAUNCHER = "100001";
	private static final String OTHER_APP = "100002";
	private static final String CANNOT_READ = "The gateway cannot read this token's scopes. " + TokenCheck.HOW_TO;

	private final TokenCheck check = new TokenCheck(Set.of(LAUNCHER));

	@Test
	public void testRefusalWithViewAndDownload() {
		// call under test
		Optional<String> refusal = check.refusal(token("view", "download"));

		assertEquals(Optional.empty(), refusal);
	}

	@Test
	public void testRefusalWithViewOnly() {
		// call under test
		Optional<String> refusal = check.refusal(token("view"));

		assertEquals(Optional.empty(), refusal);
	}

	@Test
	public void testRefusalWithModify() {
		// call under test
		Optional<String> refusal = check.refusal(token("view", "download", "modify"));

		assertEquals(Optional.of("This token also has the scopes modify. " + TokenCheck.HOW_TO), refusal);
	}

	@Test
	public void testRefusalWithSignInSessionToken() {
		// the token Synapse's sign-in gives: Synapse's own client, 0, with every scope
		String token = appToken("0", "openid", "email", "profile", "ga4gh_passport_v1", "view", "download", "modify",
				"authorize", "offline_access");

		// call under test
		Optional<String> refusal = check.refusal(token);

		assertEquals(Optional.of("This token also has the scopes openid, email, profile, ga4gh_passport_v1, modify,"
				+ " authorize, offline_access. " + TokenCheck.HOW_TO), refusal);
	}

	@Test
	public void testRefusalWithNoScopes() {
		// call under test
		Optional<String> refusal = check.refusal(token());

		// a token that may do nothing becomes a key that can do nothing
		assertEquals(Optional.empty(), refusal);
	}

	@Test
	public void testRefusalWithListedApp() {
		// call under test
		Optional<String> refusal = check.refusal(appToken(LAUNCHER, "view", "download"));

		assertEquals(Optional.empty(), refusal);
	}

	@Test
	public void testRefusalWithListedAppAsListOfOne() {
		// call under test
		Optional<String> refusal = check.refusal(appToken(List.of(LAUNCHER), "download", "view"));

		assertEquals(Optional.empty(), refusal);
	}

	@Test
	public void testRefusalWithListedAppAndOtherScopes() {
		// the scopes an app asks for at consent; it narrows them to view and download when it refreshes
		String token = appToken(LAUNCHER, "openid", "view", "download", "offline_access");

		// call under test
		Optional<String> refusal = check.refusal(token);

		assertEquals(Optional.of("This token also has the scopes openid, offline_access. " + TokenCheck.HOW_TO),
				refusal);
	}

	@Test
	public void testRefusalWithAppNotListed() {
		// call under test
		Optional<String> refusal = check.refusal(appToken(OTHER_APP, "view", "download"));

		assertEquals(Optional.of("This token belongs to the Synapse app 100002, which this gateway does not give S3"
				+ " keys to. " + TokenCheck.HOW_TO), refusal);
	}

	@Test
	public void testRefusalWithNoAppsListed() {
		TokenCheck patsOnly = new TokenCheck(Set.of());

		// call under test
		Optional<String> refusal = patsOnly.refusal(appToken(LAUNCHER, "view", "download"));

		assertEquals(Optional.of("This token belongs to the Synapse app 100001, which this gateway does not give S3"
				+ " keys to. " + TokenCheck.HOW_TO), refusal);
		// call under test
		assertEquals(Optional.empty(), patsOnly.refusal(token("view", "download")));
	}

	@Test
	public void testRefusalWithAppTokenNamingNoSingleApp() {
		for (Object audience : List.of(List.of(), List.of(LAUNCHER, OTHER_APP), List.of(100001), 100001)) {

			// call under test
			Optional<String> refusal = check.refusal(appToken(audience, "view", "download"));

			assertEquals(Optional.of("This token belongs to the Synapse app (none named), which this gateway does"
					+ " not give S3 keys to. " + TokenCheck.HOW_TO), refusal, audience.toString());
		}
		JSONObject withoutAudience = claims("view", "download").put("token_type", "OIDC_ACCESS_TOKEN");

		// call under test
		Optional<String> refusal = check.refusal(jwt(withoutAudience));

		assertEquals(Optional.of("This token belongs to the Synapse app (none named), which this gateway does not give"
				+ " S3 keys to. " + TokenCheck.HOW_TO), refusal);
	}

	@Test
	public void testRefusalWithOtherTokenTypes() {
		String refused = "The gateway gives S3 keys only for personal access tokens and the tokens of the Synapse apps"
				+ " it lists, and cannot tell which this is. " + TokenCheck.HOW_TO;
		for (JSONObject claims : List.of(claims("view", "download"),
				claims("view", "download").put("token_type", "OIDC_ID_TOKEN").put("aud", LAUNCHER),
				claims("view", "download").put("token_type", 7))) {

			// call under test
			Optional<String> refusal = check.refusal(jwt(claims));

			assertEquals(Optional.of(refused), refusal, claims.toString());
		}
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
			Optional<String> refusal = check.refusal(token);

			assertEquals(Optional.of(CANNOT_READ), refusal, token);
		}
	}

	@Test
	public void testRefusalWithNull() {
		// call under test
		Optional<String> refusal = check.refusal(null);

		assertEquals(Optional.of(CANNOT_READ), refusal);
	}

	@Test
	public void testConstructorCopiesTheApps() {
		Set<String> apps = new HashSet<>(Set.of(LAUNCHER));
		TokenCheck copied = new TokenCheck(apps);
		apps.add(OTHER_APP);

		// call under test
		Optional<String> refusal = copied.refusal(appToken(OTHER_APP, "view"));

		assertEquals(Optional.of("This token belongs to the Synapse app 100002, which this gateway does not give S3"
				+ " keys to. " + TokenCheck.HOW_TO), refusal);
	}

	/** A personal access token shaped like Synapse's: a JWT whose claim access.scope lists the scopes. */
	static String token(String... scopes) {
		return jwt(claims(scopes).put("token_type", "PERSONAL_ACCESS_TOKEN").put("aud", "0"));
	}

	/** An OAuth app's access token shaped like Synapse's, issued to the audience (the app's client ID). */
	static String appToken(Object audience, String... scopes) {
		return jwt(claims(scopes).put("token_type", "OIDC_ACCESS_TOKEN").put("aud", audience));
	}

	private static JSONObject claims(String... scopes) {
		return new JSONObject().put("sub", "3350396").put("access", new JSONObject().put("scope", List.of(scopes)));
	}

	private static String jwt(JSONObject claims) {
		return encode("{\"alg\":\"RS256\"}") + "." + encode(claims.toString()) + "." + encode("signature");
	}

	private static String encode(String text) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(UTF_8));
	}
}
