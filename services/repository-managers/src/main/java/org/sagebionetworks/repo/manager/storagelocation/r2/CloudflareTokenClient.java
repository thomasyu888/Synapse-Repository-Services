package org.sagebionetworks.repo.manager.storagelocation.r2;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.sagebionetworks.StackConfiguration;

/**
 * Reads and edits the buckets of Synapse's R2 token through Cloudflare's API. The token is a user API token of
 * Synapse's Cloudflare user; its resources list every bucket Synapse may reach, across the Cloudflare accounts that
 * invited that user.
 */
public class CloudflareTokenClient {

	static final String TOKENS_URL = "https://api.cloudflare.com/client/v4/user/tokens/";

	private static final Duration TIMEOUT = Duration.ofSeconds(20);

	// The fields of a token that Cloudflare's update call takes back, other than its policies.
	private static final String[] UPDATABLE_FIELDS = { "name", "status", "not_before", "expires_on", "condition" };

	private final HttpClient httpClient;
	private final StackConfiguration config;

	public CloudflareTokenClient(HttpClient httpClient, StackConfiguration config) {
		this.httpClient = httpClient;
		this.config = config;
	}

	/**
	 * @return Every R2 bucket in the resources of Synapse's R2 token
	 */
	public Set<R2Bucket> getBuckets() {
		Set<R2Bucket> buckets = new HashSet<>();
		JSONArray policies = getToken().getJSONArray("policies");
		for (int i = 0; i < policies.length(); i++) {
			for (String resource : policies.getJSONObject(i).getJSONObject("resources").keySet()) {
				R2Bucket.fromTokenResource(resource).ifPresent(buckets::add);
			}
		}
		return buckets;
	}

	/**
	 * Adds the bucket to the token's bucket policy, which keeps the permissions it already grants (such as Object
	 * Read & Write). The token's keys do not change.
	 */
	public void addBucket(R2Bucket bucket) {
		JSONObject token = getToken();
		JSONObject resources = findBucketPolicy(token).orElseThrow(() -> new IllegalStateException(
				"Synapse's R2 token has no policy on R2 buckets: create it with Object Read & Write on at least one bucket."))
				.getJSONObject("resources");
		if (resources.has(bucket.tokenResource())) {
			return;
		}
		resources.put(bucket.tokenResource(), "*");
		updateToken(token);
	}

	/**
	 * Removes the bucket from the token. A policy keeps its last resource, since Cloudflare does not accept a policy
	 * without one.
	 */
	public void removeBucket(R2Bucket bucket) {
		JSONObject token = getToken();
		JSONArray policies = token.getJSONArray("policies");
		boolean changed = false;
		for (int i = 0; i < policies.length(); i++) {
			JSONObject resources = policies.getJSONObject(i).getJSONObject("resources");
			if (resources.has(bucket.tokenResource()) && resources.length() > 1) {
				resources.remove(bucket.tokenResource());
				changed = true;
			}
		}
		if (changed) {
			updateToken(token);
		}
	}

	static Optional<JSONObject> findBucketPolicy(JSONObject token) {
		JSONArray policies = token.getJSONArray("policies");
		for (int i = 0; i < policies.length(); i++) {
			JSONObject policy = policies.getJSONObject(i);
			boolean allows = "allow".equals(policy.optString("effect"));
			if (allows && policy.getJSONObject("resources").keySet().stream().anyMatch(R2Bucket::isTokenResource)) {
				return Optional.of(policy);
			}
		}
		return Optional.empty();
	}

	JSONObject getToken() {
		return send(request().GET().build());
	}

	void updateToken(JSONObject token) {
		send(request()
				.header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString(createUpdateBody(token).toString()))
				.build());
	}

	/**
	 * @return The body of Cloudflare's token update call: the token's own fields, without the ones Cloudflare sets
	 *         (its ID and dates), and its policies with only the IDs of their permission groups.
	 */
	static JSONObject createUpdateBody(JSONObject token) {
		JSONObject body = new JSONObject();
		for (String field : UPDATABLE_FIELDS) {
			if (token.has(field)) {
				body.put(field, token.get(field));
			}
		}
		JSONArray policies = new JSONArray();
		JSONArray tokenPolicies = token.getJSONArray("policies");
		for (int i = 0; i < tokenPolicies.length(); i++) {
			JSONObject policy = tokenPolicies.getJSONObject(i);
			JSONArray groups = new JSONArray();
			JSONArray policyGroups = policy.getJSONArray("permission_groups");
			for (int j = 0; j < policyGroups.length(); j++) {
				groups.put(new JSONObject().put("id", policyGroups.getJSONObject(j).getString("id")));
			}
			policies.put(new JSONObject()
					.put("effect", policy.getString("effect"))
					.put("resources", policy.getJSONObject("resources"))
					.put("permission_groups", groups));
		}
		return body.put("policies", policies);
	}

	private HttpRequest.Builder request() {
		return HttpRequest.newBuilder(URI.create(TOKENS_URL + config.getR2AccessKeyId()))
				.timeout(TIMEOUT)
				.header("Authorization", "Bearer " + config.getCloudflareApiToken());
	}

	private JSONObject send(HttpRequest request) {
		HttpResponse<String> response;
		try {
			response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
		} catch (IOException e) {
			throw new IllegalStateException("Could not reach Cloudflare's API: " + e.getMessage(), e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while calling Cloudflare's API", e);
		}
		JSONObject body;
		try {
			body = new JSONObject(response.body());
		} catch (JSONException e) {
			throw new IllegalStateException("Cloudflare's API answered " + request.method() + " with status " + response.statusCode());
		}
		if (!body.optBoolean("success")) {
			throw new IllegalStateException("Cloudflare's API refused " + request.method() + " on Synapse's R2 token: " + body.opt("errors"));
		}
		return body.getJSONObject("result");
	}

}
