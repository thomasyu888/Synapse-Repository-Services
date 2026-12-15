package org.sagebionetworks.s3gateway.synapse;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * {@link SynapseApi} over Synapse's REST API. It carries the caller's token as it is and decides nothing itself: every
 * answer, and every refusal, is Synapse's.
 * <p>
 * Calls that Synapse answers with a status other than 2xx throw {@link SynapseApiException}; calls that get no answer
 * (Synapse unreachable, or silent for {@link #REQUEST_TIMEOUT}) throw {@link UncheckedIOException}.
 */
public class HttpSynapseApi implements SynapseApi {

	static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

	static final String MEET_ACCESS_REQUIREMENT = "org.sagebionetworks.repo.model.download.MeetAccessRequirement";
	static final String ENABLE_TWO_FA = "org.sagebionetworks.repo.model.download.EnableTwoFa";
	static final String REQUEST_DOWNLOAD = "org.sagebionetworks.repo.model.download.RequestDownload";
	static final String AUTHENTICATE_WITH_IDENTITY_PROVIDER = "org.sagebionetworks.repo.model.download.AuthenticateWithIdentityProvider";

	private static final String CONCRETE_TYPE = "concreteType";
	private static final String ACCESS_REQUIREMENT_ID = "accessRequirementId";
	private static final String BENEFACTOR_ID = "benefactorId";
	private static final String IDENTITY_PROVIDERS = "identityProviders";

	// the names Synapse's own pages give the values of IdentityProviderName
	private static final Map<String, String> IDENTITY_PROVIDER_NAMES = Map.of(
			"SYNAPSE", "Synapse",
			"GOOGLE_OAUTH_2_0", "Google",
			"ORCID", "ORCID",
			"ARCUS_BIOSCIENCES", "Arcus Biosciences",
			"SAGE_BIONETWORKS", "Sage Bionetworks",
			"NIH_RESEARCHER_AUTH_SERVICE", "NIH RAS");

	private final String repoBase;
	private final String fileBase;
	private final HttpClient http;

	/**
	 * @param endpoint Synapse's services root, e.g. http://backend:8080/services-repository-develop-SNAPSHOT (a trailing
	 *                 slash is allowed); /repo/v1 and /file/v1 are appended to it
	 */
	public HttpSynapseApi(URI endpoint, HttpClient http) {
		Objects.requireNonNull(endpoint, "endpoint");
		this.http = Objects.requireNonNull(http, "http");
		String root = endpoint.toString();
		while (root.endsWith("/")) {
			root = root.substring(0, root.length() - 1);
		}
		this.repoBase = root + "/repo/v1";
		this.fileBase = root + "/file/v1";
	}

	@Override
	public UserProfileInfo getMyProfile(String token) {
		JSONObject profile = getJson(repoBase + "/userProfile", token);
		return new UserProfileInfo(stringOrNull(profile, "ownerId"), stringOrNull(profile, "userName"));
	}

	@Override
	public Optional<String> lookupChild(String token, String parentId, String entityName) {
		JSONObject lookup = new JSONObject();
		// no parentId looks up a project by name
		if (parentId != null) {
			lookup.put("parentId", parentId);
		}
		lookup.put("entityName", entityName);
		try {
			return Optional.of(postJson(repoBase + "/entity/child", token, lookup).getString("id"));
		} catch (SynapseApiException e) {
			if (e.isNotFound()) {
				return Optional.empty();
			}
			throw e;
		}
	}

	@Override
	public Optional<String> getEntityIdForAlias(String token, String alias) {
		try {
			return Optional.of(getJson(repoBase + "/entity/alias/" + encode(alias), token).getString("id"));
		} catch (SynapseApiException e) {
			if (e.isNotFound()) {
				return Optional.empty();
			}
			throw e;
		}
	}

	@Override
	public ChildrenPage getChildren(String token, String parentId, String nextPageToken) {
		JSONObject request = new JSONObject()
				.put("parentId", parentId)
				.put("includeTypes", new JSONArray(List.of("folder", "file")))
				.put("sortBy", "NAME")
				.put("sortDirection", "ASC");
		if (nextPageToken != null) {
			request.put("nextPageToken", nextPageToken);
		}
		JSONObject response = postJson(repoBase + "/entity/children", token, request);
		List<ChildInfo> children = new ArrayList<>();
		for (JSONObject header : objects(response.optJSONArray("page"))) {
			String modifiedOn = stringOrNull(header, "modifiedOn");
			children.add(new ChildInfo(stringOrNull(header, "id"), stringOrNull(header, "name"),
					stringOrNull(header, "type"), modifiedOn == null ? null : Instant.parse(modifiedOn)));
		}
		return new ChildrenPage(children, stringOrNull(response, "nextPageToken"));
	}

	@Override
	public EntityInfo getEntity(String token, String entityId, Long versionNumber) {
		JSONObject entity = getJson(repoBase + entityPath(entityId, versionNumber), token);
		String modifiedOn = stringOrNull(entity, "modifiedOn");
		return new EntityInfo(stringOrNull(entity, "id"), stringOrNull(entity, CONCRETE_TYPE),
				stringOrNull(entity, "name"), stringOrNull(entity, "parentId"), longOrNull(entity, "versionNumber"),
				stringOrNull(entity, "dataFileHandleId"), modifiedOn == null ? null : Instant.parse(modifiedOn));
	}

	@Override
	public List<PathElement> getEntityPath(String token, String entityId) {
		JSONObject entityPath = getJson(repoBase + entityPath(entityId, null) + "/path", token);
		List<PathElement> path = new ArrayList<>();
		for (JSONObject header : objects(entityPath.optJSONArray("path"))) {
			path.add(new PathElement(stringOrNull(header, "id"), stringOrNull(header, "name"),
					stringOrNull(header, "type")));
		}
		return path;
	}

	@Override
	public boolean canDownload(String token, String entityId) {
		return getJson(repoBase + entityPath(entityId, null) + "/permissions", token).optBoolean("canDownload", false);
	}

	@Override
	public FileHandleInfo getFileHandle(String token, String entityId, Long versionNumber, String fileHandleId) {
		JSONObject results = getJson(repoBase + entityPath(entityId, versionNumber) + "/filehandles", token);
		// the list also holds the file's preview, when it has one
		for (JSONObject handle : objects(results.optJSONArray("list"))) {
			if (Objects.equals(fileHandleId, stringOrNull(handle, "id"))) {
				return fileHandle(handle);
			}
		}
		throw new SynapseApiException(404, "File handle " + fileHandleId + " is not the file of " + entityId
				+ (versionNumber == null ? "" : " version " + versionNumber));
	}

	@Override
	public FileHandleInfo getDataFileHandle(String token, String entityId) {
		JSONObject results = getJson(repoBase + entityPath(entityId, null) + "/filehandles", token);
		for (JSONObject handle : objects(results.optJSONArray("list"))) {
			if (!handle.optBoolean("isPreview", false)) {
				return fileHandle(handle);
			}
		}
		throw new SynapseApiException(404, entityId + " has no file handle");
	}

	private static FileHandleInfo fileHandle(JSONObject handle) {
		return new FileHandleInfo(stringOrNull(handle, "id"), handle.optLong("contentSize", -1L),
				stringOrNull(handle, "contentMd5"), stringOrNull(handle, "contentType"),
				stringOrNull(handle, "fileName"));
	}

	@Override
	public URI getDownloadUrl(String token, String fileHandleId, String entityId) {
		String url = fileBase + "/file/" + encode(fileHandleId) + "?fileAssociateType=FileEntity&fileAssociateId="
				+ encode(entityId) + "&redirect=false";
		// with redirect=false Synapse answers 200 with the URL as text/plain, rather than a redirect to it
		return URI.create(send(request(url, token).GET().build()).trim());
	}

	@Override
	public List<String> getRequiredDownloadActions(String token, String entityId) {
		JSONObject required = getJson(repoBase + entityPath(entityId, null) + "/actions/download", token);
		List<String> actions = new ArrayList<>();
		for (JSONObject action : objects(required.optJSONArray("actions"))) {
			actions.add(describe(action));
		}
		return actions;
	}

	/** One plain sentence for one of Synapse's download actions, naming what to do and where. */
	static String describe(JSONObject action) {
		String type = stringOrNull(action, CONCRETE_TYPE);
		String requirementId = stringOrNull(action, ACCESS_REQUIREMENT_ID);
		String benefactorId = stringOrNull(action, BENEFACTOR_ID);
		if (MEET_ACCESS_REQUIREMENT.equals(type) && requirementId != null) {
			return "Meet access requirement " + requirementId + " (accept its terms, or request access, in Synapse)";
		}
		if (ENABLE_TWO_FA.equals(type) && requirementId != null) {
			return "Turn on two-factor authentication (required by access requirement " + requirementId + ")";
		}
		if (REQUEST_DOWNLOAD.equals(type) && benefactorId != null) {
			return "Ask for download permission on syn" + benefactorId;
		}
		if (AUTHENTICATE_WITH_IDENTITY_PROVIDER.equals(type) && requirementId != null) {
			return "Sign in to Synapse through " + identityProviders(action.optJSONArray(IDENTITY_PROVIDERS))
					+ " (required by access requirement " + requirementId + ")";
		}
		return describeUnknown(action, type);
	}

	// an action this gateway does not know yet still names its type and fields, so the user can look it up
	private static String describeUnknown(JSONObject action, String type) {
		String name = type == null ? "an unnamed action" : type.substring(type.lastIndexOf('.') + 1);
		String details = action.keySet().stream()
				.filter(key -> !CONCRETE_TYPE.equals(key))
				.sorted()
				.map(key -> key + " " + action.get(key))
				.collect(Collectors.joining(", "));
		return "Complete the step Synapse requires: " + name + (details.isEmpty() ? "" : " (" + details + ")");
	}

	private static String identityProviders(JSONArray providers) {
		List<String> names = new ArrayList<>();
		if (providers != null) {
			for (int i = 0; i < providers.length(); i++) {
				String provider = providers.optString(i, null);
				if (provider != null) {
					names.add(IDENTITY_PROVIDER_NAMES.getOrDefault(provider, provider));
				}
			}
		}
		return names.isEmpty() ? "an identity provider the requirement accepts" : String.join(" or ", names);
	}

	private JSONObject getJson(String url, String token) {
		return new JSONObject(send(request(url, token).GET().build()));
	}

	private JSONObject postJson(String url, String token, JSONObject body) {
		// without a charset Synapse reads the body as ISO-8859-1, which would garble names outside ASCII
		HttpRequest request = request(url, token)
				.header("Content-Type", "application/json; charset=UTF-8")
				.POST(BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
				.build();
		return new JSONObject(send(request));
	}

	private static HttpRequest.Builder request(String url, String token) {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
				.timeout(REQUEST_TIMEOUT)
				.header("Accept", "application/json");
		if (token != null) {
			try {
				builder.header("Authorization", "Bearer " + token);
			} catch (IllegalArgumentException e) {
				// The JDK's message quotes the header's value, the token, so it is not kept as the cause. A token that
				// cannot even be sent is one Synapse would refuse.
				throw new SynapseApiException(401, "The token is not a valid bearer token");
			}
		}
		return builder;
	}

	private String send(HttpRequest request) {
		HttpResponse<String> response;
		try {
			response = sendRetryingStaleConnection(request);
		} catch (IOException e) {
			throw new UncheckedIOException(noAnswer(request), e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new UncheckedIOException(noAnswer(request), new InterruptedIOException(e.getMessage()));
		}
		if (response.statusCode() / 100 != 2) {
			throw new SynapseApiException(response.statusCode(), reason(response.body()));
		}
		return response.body();
	}

	private HttpResponse<String> sendRetryingStaleConnection(HttpRequest request)
			throws IOException, InterruptedException {
		try {
			return http.send(request, BodyHandlers.ofString());
		} catch (HttpTimeoutException e) {
			throw e;
		} catch (IOException e) {
			// A pooled keep-alive connection Synapse already closed fails before any byte of an answer. Every call
			// here only reads (the POSTs that look up and list children included), so it is safe to send again, once, on a new connection.
			return http.send(request, BodyHandlers.ofString());
		}
	}

	// names the call without its query or headers
	private static String noAnswer(HttpRequest request) {
		return "Synapse did not answer " + request.method() + " " + request.uri().getRawPath();
	}

	/** The reason field of Synapse's JSON error response, or the whole body when it is not JSON or has no reason. */
	static String reason(String body) {
		try {
			String reason = stringOrNull(new JSONObject(body), "reason");
			if (reason != null) {
				return reason;
			}
		} catch (JSONException e) {
			// not JSON, e.g. a proxy's own error page: the body is all there is to report
		}
		return body;
	}

	private static String entityPath(String entityId, Long versionNumber) {
		String path = "/entity/" + encode(entityId);
		return versionNumber == null ? path : path + "/version/" + versionNumber;
	}

	// safe in a path segment as in a query value: URLEncoder writes a space as "+", which a path would keep
	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
	}

	private static List<JSONObject> objects(JSONArray array) {
		List<JSONObject> objects = new ArrayList<>();
		if (array != null) {
			for (int i = 0; i < array.length(); i++) {
				JSONObject object = array.optJSONObject(i);
				if (object != null) {
					objects.add(object);
				}
			}
		}
		return objects;
	}

	private static String stringOrNull(JSONObject json, String key) {
		return json.optString(key, null);
	}

	private static Long longOrNull(JSONObject json, String key) {
		return json.isNull(key) ? null : json.getLong(key);
	}
}
