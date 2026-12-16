package org.sagebionetworks.identity.synapse;

import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.sagebionetworks.identity.http.JsonHttp;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * {@link SynapseClient} over plain HTTP.
 */
public class HttpSynapseClient implements SynapseClient {

	private final JsonHttp http;
	private final String repoUrl;
	private final String authUrl;
	private final String fileUrl;

	/**
	 * @param repoUrl e.g. http://backend:8080/services-repository-develop-SNAPSHOT/repo/v1
	 * @param authUrl e.g. .../auth/v1
	 * @param fileUrl e.g. .../file/v1; when null, derived from repoUrl
	 */
	public HttpSynapseClient(JsonHttp http, String repoUrl, String authUrl, String fileUrl) {
		this.http = http;
		this.repoUrl = JsonHttp.trimTrailingSlash(repoUrl);
		this.authUrl = authUrl != null ? JsonHttp.trimTrailingSlash(authUrl) : sibling(this.repoUrl, "auth");
		this.fileUrl = fileUrl != null ? JsonHttp.trimTrailingSlash(fileUrl) : sibling(this.repoUrl, "file");
	}

	/** .../repo/v1 to .../{name}/v1 */
	public static String sibling(String repoUrl, String name) {
		if (repoUrl == null) {
			return null;
		}
		String u = JsonHttp.trimTrailingSlash(repoUrl);
		if (u.endsWith("/repo/v1")) {
			return u.substring(0, u.length() - "/repo/v1".length()) + "/" + name + "/v1";
		}
		throw new IllegalArgumentException("Cannot derive the " + name + " URL from " + repoUrl);
	}

	@Override
	public String login2(String username, String password) {
		Map<String, String> body = new LinkedHashMap<>();
		body.put("username", username);
		body.put("password", password);
		JsonNode json = check(call(() -> http.postJson(authUrl + "/login2", null, body)));
		String token = text(json, "accessToken");
		if (token == null) {
			throw new SynapseClientException(502, "login2 returned no accessToken", null);
		}
		return token;
	}

	@Override
	public SynapseUserProfile getMyUserProfile(String accessToken) {
		JsonNode json = check(call(() -> http.getJson(repoUrl + "/userProfile", accessToken)));
		return new SynapseUserProfile(text(json, "ownerId"), text(json, "userName"));
	}

	@Override
	public List<PathEntry> getEntityPath(String accessToken, String entityId) {
		JsonNode json = check(call(() -> http.getJson(repoUrl + "/entity/" + enc(entityId) + "/path", accessToken)));
		List<PathEntry> path = new ArrayList<>();
		for (JsonNode h : json.path("path")) {
			path.add(new PathEntry(text(h, "id"), text(h, "name"), text(h, "type")));
		}
		return path;
	}

	@Override
	public EntityPermissions getEntityPermissions(String accessToken, String entityId) {
		JsonNode json = check(call(() -> http.getJson(repoUrl + "/entity/" + enc(entityId) + "/permissions", accessToken)));
		return new EntityPermissions(json.path("canDownload").asBoolean(false), json.path("canUpload").asBoolean(false));
	}

	@Override
	public UploadDestination getDefaultUploadDestination(String accessToken, String containerId) {
		JsonNode j = check(call(() -> http.getJson(fileUrl + "/entity/" + enc(containerId) + "/uploadDestination", accessToken)));
		Long storageLocationId = j.hasNonNull("storageLocationId") ? j.get("storageLocationId").asLong() : null;
		return new UploadDestination(text(j, "concreteType"), storageLocationId, text(j, "bucket"), text(j, "baseKey"),
				text(j, "brokerUrl"), text(j, "endpointUrl"), text(j, "keyPrefix"), text(j, "roleArn"),
				text(j, "externalId"), text(j, "kmsKeyArn"));
	}

	private static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}

	private static String text(JsonNode n, String field) {
		JsonNode v = n.get(field);
		return v == null || v.isNull() ? null : v.asText();
	}

	private interface Call {
		JsonHttp.Response run();
	}

	private static JsonHttp.Response call(Call c) {
		try {
			return c.run();
		} catch (UncheckedIOException e) {
			throw new SynapseClientException("Synapse is unreachable: " + e.getMessage(), e);
		}
	}

	private static JsonNode check(JsonHttp.Response r) {
		if (r.isSuccess()) {
			return r.json();
		}
		String reason = "Synapse answered " + r.status();
		String errorCode = null;
		try {
			JsonNode err = r.json();
			if (err.hasNonNull("reason")) {
				reason = err.get("reason").asText();
			}
			if (err.hasNonNull("errorCode")) {
				errorCode = err.get("errorCode").asText();
			}
		} catch (RuntimeException notJson) {
			// keep the generic reason
		}
		throw new SynapseClientException(r.status(), reason, errorCode);
	}
}
