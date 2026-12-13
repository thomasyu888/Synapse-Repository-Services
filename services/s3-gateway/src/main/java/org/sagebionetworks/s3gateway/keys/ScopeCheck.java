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
 * Whether a Synapse token may become an S3 key: only one whose scopes are {@code view} and {@code download}, or fewer.
 * A key can only list and download, and a token that may also change things would let whoever holds the key, or a
 * compromised gateway, make those changes in Synapse as the user.
 */
public final class ScopeCheck {

	/** The scopes a token behind an S3 key may have. */
	public static final Set<String> ALLOWED = Set.of("view", "download");

	static final String HOW_TO = "An S3 key may carry only the view and download scopes: make a Synapse personal"
			+ " access token with just those (Account Settings > Personal Access Tokens)";

	private static final String CLAIM_ACCESS = "access";
	private static final String CLAIM_SCOPE = "scope";

	private ScopeCheck() {
	}

	/**
	 * Why the token may not become an S3 key, or empty when it may.
	 * <p>
	 * The token's claims are read without checking its signature, so call this only for a token Synapse has just
	 * accepted: its claims are then Synapse's own.
	 */
	public static Optional<String> refusal(String token) {
		Optional<List<String>> scopes = scopes(token);
		if (scopes.isEmpty()) {
			return Optional.of("The gateway cannot read this token's scopes. " + HOW_TO);
		}
		List<String> beyond = scopes.get().stream().filter(scope -> !ALLOWED.contains(scope)).toList();
		if (beyond.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of("This token also has the scopes " + String.join(", ", beyond) + ". " + HOW_TO);
	}

	// A Synapse access token is a JWT whose claim access.scope lists its scopes
	private static Optional<List<String>> scopes(String token) {
		String[] parts = token == null ? new String[0] : token.split("\\.", -1);
		if (parts.length != 3) {
			return Optional.empty();
		}
		try {
			JSONObject claims = new JSONObject(new String(Base64.getUrlDecoder().decode(parts[1]), UTF_8));
			JSONArray array = claims.getJSONObject(CLAIM_ACCESS).getJSONArray(CLAIM_SCOPE);
			List<String> scopes = new ArrayList<>(array.length());
			for (int i = 0; i < array.length(); i++) {
				scopes.add(array.getString(i));
			}
			return Optional.of(scopes);
		} catch (IllegalArgumentException | JSONException e) {
			// not base64url, not JSON, or no list of strings at access.scope
			return Optional.empty();
		}
	}
}
