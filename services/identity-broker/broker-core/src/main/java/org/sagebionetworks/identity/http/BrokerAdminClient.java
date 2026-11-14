package org.sagebionetworks.identity.http;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Calls the broker's admin API (HTTP basic {@code broker-admin}). Used by the
 * snapshot import CLI and, to record {@code MIGRATED} audit rows, by the
 * Keycloak SPI. Never used by the Synapse backend.
 */
public class BrokerAdminClient {

	public static final String ADMIN_USER = "broker-admin";

	private final JsonHttp http;
	private final String brokerUrl;
	private final String authorization;

	public BrokerAdminClient(JsonHttp http, String brokerUrl, String adminPassword) {
		this.http = http;
		this.brokerUrl = JsonHttp.trimTrailingSlash(brokerUrl);
		this.authorization = JsonHttp.basicAuth(ADMIN_USER, adminPassword);
	}

	/**
	 * POST /admin/bindings. Returns the HTTP status: 200 or 201 when bound (or
	 * already bound the same way), 409 when either side is bound elsewhere.
	 */
	public JsonHttp.Response createBinding(String loginSub, String synapseUserId, String source, String snapshotSha256) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("loginSub", loginSub);
		body.put("synapseUserId", synapseUserId);
		body.put("source", source);
		body.put("snapshotSha256", snapshotSha256);
		return http.postJson(brokerUrl + "/admin/bindings", authorization, body);
	}

	/**
	 * POST /admin/audit for the events only an operator tool or the login service
	 * reports: {@code SNAPSHOT_IMPORT}, {@code MIGRATED} and the project storage
	 * migration's {@code MIGRATION_*} steps.
	 */
	public JsonHttp.Response appendAudit(Map<String, Object> row) {
		return http.postJson(brokerUrl + "/admin/audit", authorization, row);
	}

	/**
	 * POST /admin/migration/{projectId}/window: the broker admits the migration
	 * principal to the project's bucket and key (creating them when missing)
	 * until {@link #closeMigrationWindow(String)}. The body names the bucket and
	 * the key: {@code {"projectId", "bucket", "kmsKeyArn", "open", "openedOn", ...}}.
	 */
	public JsonHttp.Response openMigrationWindow(String projectId) {
		return http.postJson(migrationWindowUrl(projectId), authorization, Map.of());
	}

	/** DELETE /admin/migration/{projectId}/window. Closing a closed window is a no-op. */
	public JsonHttp.Response closeMigrationWindow(String projectId) {
		return http.send(http.request(migrationWindowUrl(projectId)).header("Authorization", authorization).DELETE()
				.build());
	}

	/** GET /admin/migration/{projectId}/window. */
	public JsonHttp.Response migrationWindow(String projectId) {
		return http.send(http.request(migrationWindowUrl(projectId)).header("Authorization", authorization).GET()
				.build());
	}

	private String migrationWindowUrl(String projectId) {
		if (projectId == null || !projectId.matches("\\d{1,19}")) {
			throw new IllegalArgumentException("projectId must be numeric, without syn: " + projectId);
		}
		return brokerUrl + "/admin/migration/" + projectId + "/window";
	}
}
