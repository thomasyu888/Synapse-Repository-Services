package org.sagebionetworks.identity.cli.migration;

import java.util.LinkedHashMap;
import java.util.Map;

import org.sagebionetworks.identity.http.JsonHttp;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * {@link SynapseAdmin} over Synapse's REST API with an administrator's access token. In the sandbox the token is
 * minted for the bootstrap admin (user 1) with HTTP basic {@code admin:admin}; in a stack an operator passes their own.
 */
public class HttpSynapseAdmin implements SynapseAdmin {

	public static final String S3_FILE_HANDLE = "org.sagebionetworks.repo.model.file.S3FileHandle";

	private final JsonHttp http;
	private final String repoUrl;
	private final String fileUrl;
	private final String bearer;

	public HttpSynapseAdmin(JsonHttp http, String repoUrl, String fileUrl, String accessToken) {
		this.http = http;
		this.repoUrl = JsonHttp.trimTrailingSlash(repoUrl);
		this.fileUrl = JsonHttp.trimTrailingSlash(fileUrl);
		this.bearer = "Bearer " + accessToken;
	}

	/** The sandbox's way in: an access token for the bootstrap admin, minted with HTTP basic admin credentials. */
	public static String mintAdminToken(JsonHttp http, String repoUrl, String user, String password, String adminUserId) {
		JsonHttp.Response r = http.send(http.request(JsonHttp.trimTrailingSlash(repoUrl) + "/admin/user/" + adminUserId
				+ "/token").header("Authorization", JsonHttp.basicAuth(user, password)).GET().build());
		check(r, "GET /admin/user/" + adminUserId + "/token");
		return r.json().path("accessToken").asText();
	}

	@Override
	public UploadDestination defaultUploadDestination(String containerId) {
		JsonHttp.Response r = get(fileUrl + "/entity/" + containerId + "/uploadDestination");
		check(r, "GET /entity/" + containerId + "/uploadDestination");
		JsonNode j = r.json();
		return new UploadDestination(text(j, "concreteType"), text(j, "bucket"),
				j.hasNonNull("storageLocationId") ? j.get("storageLocationId").asLong() : null);
	}

	@Override
	public String createUserSignedFileHandle(NewFileHandle h) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("concreteType", S3_FILE_HANDLE);
		body.put("createdBy", h.createdBy());
		body.put("bucketName", h.bucketName());
		body.put("key", h.key());
		body.put("storageLocationId", h.storageLocationId());
		body.put("fileName", h.fileName());
		body.put("contentType", h.contentType());
		body.put("contentMd5", h.contentMd5());
		body.put("contentSize", h.contentSize());
		JsonHttp.Response r = http.postJson(repoUrl + "/admin/externalFileHandle/s3/userSigned", bearer, body);
		check(r, "POST /admin/externalFileHandle/s3/userSigned");
		return r.json().path("id").asText();
	}

	@Override
	public void swapFileHandle(String entityId, long versionNumber, String oldFileHandleId, String newFileHandleId) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("oldFileHandleId", oldFileHandleId);
		body.put("newFileHandleId", newFileHandleId);
		String path = "/entity/" + entityId + "/version/" + versionNumber + "/filehandle";
		JsonHttp.Response r = http.send(http.request(repoUrl + path).header("Authorization", bearer)
				.header("Content-Type", "application/json").PUT(JsonHttp.jsonBody(body)).build());
		if (r.status() == 409) {
			throw new ConflictException("PUT " + path + " answered 409: " + r.body());
		}
		check(r, "PUT " + path);
	}

	@Override
	public String versionFileHandleId(String entityId, long versionNumber) {
		String path = "/entity/" + entityId + "/version/" + versionNumber;
		JsonHttp.Response r = get(repoUrl + path);
		check(r, "GET " + path);
		return text(r.json(), "dataFileHandleId");
	}

	private JsonHttp.Response get(String url) {
		return http.send(http.request(url).header("Authorization", bearer).GET().build());
	}

	private static String text(JsonNode j, String field) {
		return j.hasNonNull(field) ? j.get(field).asText() : null;
	}

	static void check(JsonHttp.Response r, String call) {
		if (!r.isSuccess()) {
			throw new IllegalStateException("Synapse " + call + " answered " + r.status() + ": "
					+ (r.body() == null ? "" : r.body().substring(0, Math.min(400, r.body().length()))));
		}
	}
}
