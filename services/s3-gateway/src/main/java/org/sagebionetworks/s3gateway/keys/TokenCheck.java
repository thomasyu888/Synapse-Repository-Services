package org.sagebionetworks.s3gateway.keys;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Whether a Synapse token may become an S3 key. Two rules:
 * <ol>
 * <li>Its scopes are {@code view} and {@code download}, or fewer. A key can only list and download, and a token that
 * may also change things would let whoever holds the key, or a compromised gateway, make those changes in Synapse as
 * the user.</li>
 * <li>It is the user's own personal access token, or the access token of a Synapse OAuth app this gateway lists (by
 * client ID). Any app a user has approved holds such tokens; the list keeps the gateway to the apps meant to read
 * through it, such as a launcher that runs workflows as the user.</li>
 * </ol>
 * The token's claims are read without checking its signature, so call {@link #refusal(String)} only for a token
 * Synapse has just accepted: its claims are then Synapse's own.
 */
public final class TokenCheck {

	/** The scopes a token behind an S3 key may have. */
	public static final Set<String> ALLOWED_SCOPES = Set.of("view", "download");

	static final String HOW_TO = "An S3 key may carry only the view and download scopes: make a Synapse personal"
			+ " access token with just those (Account Settings > Personal Access Tokens)";

	static final String PERSONAL_ACCESS_TOKEN = "PERSONAL_ACCESS_TOKEN";
	static final String OAUTH_ACCESS_TOKEN = "OIDC_ACCESS_TOKEN";

	private static final String CLAIM_ACCESS = "access";
	private static final String CLAIM_SCOPE = "scope";
	private static final String CLAIM_TOKEN_TYPE = "token_type";
	private static final String CLAIM_AUDIENCE = "aud";

	private final Set<String> allowedApps;

	/**
	 * @param allowedApps the client IDs of the Synapse OAuth apps whose access tokens may become S3 keys; empty for
	 *                    personal access tokens only
	 */
	public TokenCheck(Set<String> allowedApps) {
		this.allowedApps = Set.copyOf(allowedApps);
	}

	/** Why the token may not become an S3 key, or empty when it may. */
	public Optional<String> refusal(String token) {
		Optional<JSONObject> claims = claims(token);
		Optional<List<String>> scopes = claims.flatMap(TokenCheck::scopes);
		if (scopes.isEmpty()) {
			return Optional.of("The gateway cannot read this token's scopes. " + HOW_TO);
		}
		List<String> beyond = scopes.get().stream().filter(scope -> !ALLOWED_SCOPES.contains(scope)).toList();
		if (!beyond.isEmpty()) {
			return Optional.of("This token also has the scopes " + String.join(", ", beyond) + ". " + HOW_TO);
		}
		String type = claims.get().optString(CLAIM_TOKEN_TYPE, "");
		if (PERSONAL_ACCESS_TOKEN.equals(type)) {
			return Optional.empty();
		}
		if (!OAUTH_ACCESS_TOKEN.equals(type)) {
			return Optional.of("The gateway gives S3 keys only for personal access tokens and the tokens of the"
					+ " Synapse apps it lists, and cannot tell which this is. " + HOW_TO);
		}
		Optional<String> app = audience(claims.get());
		if (app.isPresent() && allowedApps.contains(app.get())) {
			return Optional.empty();
		}
		return Optional.of("This token belongs to the Synapse app " + app.orElse("(none named)")
				+ ", which this gateway does not give S3 keys to. " + HOW_TO);
	}

	// A Synapse access token is a JWT
	private static Optional<JSONObject> claims(String token) {
		String[] parts = token == null ? new String[0] : token.split("\\.", -1);
		if (parts.length != 3) {
			return Optional.empty();
		}
		try {
			return Optional.of(new JSONObject(new String(Base64.getUrlDecoder().decode(parts[1]), UTF_8)));
		} catch (IllegalArgumentException | JSONException e) {
			// not base64url, or not JSON
			return Optional.empty();
		}
	}

	// The claim access.scope lists the token's scopes
	private static Optional<List<String>> scopes(JSONObject claims) {
		try {
			JSONArray array = claims.getJSONObject(CLAIM_ACCESS).getJSONArray(CLAIM_SCOPE);
			List<String> scopes = new ArrayList<>(array.length());
			for (int i = 0; i < array.length(); i++) {
				scopes.add(array.getString(i));
			}
			return Optional.of(scopes);
		} catch (JSONException e) {
			// no list of strings at access.scope
			return Optional.empty();
		}
	}

	// The app a token was issued to is its audience: Synapse writes the client ID as a string, and JWT allows a list
	// of one as well
	private static Optional<String> audience(JSONObject claims) {
		Object audience = claims.opt(CLAIM_AUDIENCE);
		if (audience instanceof String single) {
			return Optional.of(single);
		}
		if (audience instanceof JSONArray list && list.length() == 1 && list.opt(0) instanceof String single) {
			return Optional.of(single);
		}
		return Optional.empty();
	}
}
