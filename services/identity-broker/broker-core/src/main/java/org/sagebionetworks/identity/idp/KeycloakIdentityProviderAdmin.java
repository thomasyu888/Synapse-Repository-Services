package org.sagebionetworks.identity.idp;

import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.sagebionetworks.identity.http.JsonHttp;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * {@link IdentityProviderAdmin} over the Keycloak admin REST API, plain HTTP.
 * Used only by the snapshot import CLI, with the master realm's admin.
 */
public class KeycloakIdentityProviderAdmin implements IdentityProviderAdmin {

	public static final String USER_STORAGE_TYPE = "org.keycloak.storage.UserStorageProvider";
	public static final String SYNAPSE_USER_ID_ATTRIBUTE = "synapseUserId";

	private final JsonHttp http;
	private final String baseUrl;
	private final String realm;
	private final String adminUser;
	private final String adminPassword;
	private final String legacyProviderName;
	private final Clock clock;

	private String adminToken;
	private Instant adminTokenExpires = Instant.EPOCH;
	private String legacyComponentId;

	/**
	 * @param baseUrl            e.g. http://127.0.0.1:8180
	 * @param realm              e.g. synapse-id
	 * @param legacyProviderName the user-storage component's name, {@code synapse-legacy}
	 */
	public KeycloakIdentityProviderAdmin(JsonHttp http, String baseUrl, String realm, String adminUser,
			String adminPassword, String legacyProviderName, Clock clock) {
		this.http = http;
		this.baseUrl = JsonHttp.trimTrailingSlash(baseUrl);
		this.realm = realm;
		this.adminUser = adminUser;
		this.adminPassword = adminPassword;
		this.legacyProviderName = legacyProviderName;
		this.clock = clock;
	}

	private String adminUrl(String path) {
		return baseUrl + "/admin/realms/" + enc(realm) + path;
	}

	private static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}

	synchronized String token() {
		if (adminToken != null && clock.instant().isBefore(adminTokenExpires)) {
			return adminToken;
		}
		String form = "grant_type=password&client_id=admin-cli&username=" + enc(adminUser) + "&password="
				+ enc(adminPassword);
		JsonHttp.Response r = http.send(http.request(baseUrl + "/realms/master/protocol/openid-connect/token")
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form)).build());
		if (!r.isSuccess()) {
			throw new IdentityProviderAdminException(r.status(), "Keycloak admin sign-in failed: " + r.body());
		}
		JsonNode j = r.json();
		adminToken = j.path("access_token").asText();
		long expiresIn = j.path("expires_in").asLong(60);
		adminTokenExpires = clock.instant().plusSeconds(Math.max(5, expiresIn - 15));
		return adminToken;
	}

	/** The id of the {@code synapse-legacy} user-storage component, the users' federation link. */
	public synchronized String legacyComponentId() {
		if (legacyComponentId == null) {
			JsonHttp.Response r = http.getJson(adminUrl("/components?type=" + enc(USER_STORAGE_TYPE) + "&name="
					+ enc(legacyProviderName)), token());
			check(r, "find the " + legacyProviderName + " component");
			for (JsonNode c : r.json()) {
				if (legacyProviderName.equals(c.path("name").asText())) {
					legacyComponentId = c.path("id").asText();
					break;
				}
			}
			if (legacyComponentId == null) {
				throw new IdentityProviderAdminException(404,
						"Realm " + realm + " has no user-storage component named " + legacyProviderName);
			}
		}
		return legacyComponentId;
	}

	@Override
	public String createLegacyUser(LegacyUserSpec user) {
		Map<String, Object> rep = new LinkedHashMap<>();
		rep.put("username", user.username().toLowerCase());
		rep.put("email", user.email());
		rep.put("emailVerified", false);
		rep.put("enabled", true);
		rep.put("attributes", Map.of(SYNAPSE_USER_ID_ATTRIBUTE, List.of(user.synapseUserId())));
		rep.put("federationLink", legacyComponentId());
		JsonHttp.Response r = http.postJson(adminUrl("/users"), "Bearer " + token(), rep);
		if (r.status() == 201) {
			String location = r.header("Location");
			if (location != null) {
				return location.substring(location.lastIndexOf('/') + 1);
			}
			return findUserIdByUsername(user.username()).orElseThrow(
					() -> new IdentityProviderAdminException(500, "Created " + user.username() + " but cannot find it"));
		}
		if (r.status() == 409) {
			// Re-running the import: keep the existing user, but only if it is the same Synapse user.
			String id = findUserIdByUsername(user.username()).orElseThrow(
					() -> new IdentityProviderAdminException(409, "Conflict creating " + user.username() + ": " + r.body()));
			JsonNode existing = getUser(id);
			String existingSynapseId = existing.path("attributes").path(SYNAPSE_USER_ID_ATTRIBUTE).path(0).asText(null);
			if (!user.synapseUserId().equals(existingSynapseId)) {
				throw new IdentityProviderAdminException(409, "User " + user.username()
						+ " exists with a different synapseUserId (" + existingSynapseId + ")");
			}
			return id;
		}
		throw new IdentityProviderAdminException(r.status(), "Creating " + user.username() + " failed: " + r.body());
	}

	JsonNode getUser(String id) {
		JsonHttp.Response r = http.getJson(adminUrl("/users/" + enc(id)), token());
		check(r, "read user " + id);
		return r.json();
	}

	@Override
	public Optional<String> findUserIdByUsername(String username) {
		JsonHttp.Response r = http.getJson(adminUrl("/users?exact=true&briefRepresentation=true&username="
				+ enc(username.toLowerCase())), token());
		check(r, "find user " + username);
		for (JsonNode u : r.json()) {
			if (username.equalsIgnoreCase(u.path("username").asText())) {
				return Optional.of(u.path("id").asText());
			}
		}
		return Optional.empty();
	}

	@Override
	public void linkFederatedIdentity(String userId, String providerAlias, String providerSubject,
			String providerUserName) {
		Map<String, Object> rep = new LinkedHashMap<>();
		rep.put("identityProvider", providerAlias);
		rep.put("userId", providerSubject);
		rep.put("userName", providerUserName == null ? providerSubject : providerUserName);
		JsonHttp.Response r = http.postJson(
				adminUrl("/users/" + enc(userId) + "/federated-identity/" + enc(providerAlias)), "Bearer " + token(), rep);
		if (r.isSuccess()) {
			return;
		}
		if (r.status() == 409) {
			// Already linked: fine only if it is the same subject.
			JsonHttp.Response existing = http.getJson(adminUrl("/users/" + enc(userId) + "/federated-identity"), token());
			check(existing, "read federated identities of " + userId);
			for (JsonNode f : existing.json()) {
				if (providerAlias.equals(f.path("identityProvider").asText())
						&& providerSubject.equals(f.path("userId").asText())) {
					return;
				}
			}
		}
		throw new IdentityProviderAdminException(r.status(),
				"Linking " + providerAlias + " to " + userId + " failed: " + r.body());
	}

	private static void check(JsonHttp.Response r, String what) {
		if (!r.isSuccess()) {
			throw new IdentityProviderAdminException(r.status(), "Keycloak could not " + what + ": " + r.body());
		}
	}
}
