package org.sagebionetworks.s3gateway.synapse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

@ExtendWith(MockitoExtension.class)
public class HttpSynapseApiTest {

	private static final String CONTEXT = "/services-repository-develop-SNAPSHOT";
	private static final String REPO = CONTEXT + "/repo/v1";
	private static final String FILE = CONTEXT + "/file/v1";
	private static final String TOKEN = "eyJ0eXAiOiJKV1QiLCJraWQiOiJXN05OOldMSlQ6U0pKRDpYU0xQ";
	private static final String JSON = "application/json";

	private static final String FILE_ENTITY_JSON = """
			{
				"name": "participants.csv",
				"id": "syn4444",
				"etag": "0b1a5c64-0c2d-4a43-9f3c-62d1a5b2e5f0",
				"createdOn": "2026-10-20T10:00:00.000Z",
				"modifiedOn": "2026-10-27T15:04:05.123Z",
				"createdBy": "3350396",
				"modifiedBy": "3350396",
				"parentId": "syn3333",
				"concreteType": "org.sagebionetworks.repo.model.FileEntity",
				"versionNumber": 3,
				"versionLabel": "3",
				"isLatestVersion": true,
				"dataFileHandleId": "5555"
			}""";

	private static final String FORBIDDEN_JSON = """
			{
				"concreteType": "org.sagebionetworks.repo.model.ErrorResponse",
				"reason": "You lack READ access to the requested entity."
			}""";

	@Mock
	private HttpClient mockHttp;
	@Mock
	private HttpResponse<String> mockResponse;
	@Captor
	private ArgumentCaptor<HttpRequest> requestCaptor;

	private HttpServer server;
	private URI endpoint;
	private HttpSynapseApi api;

	private final List<Recorded> recorded = new CopyOnWriteArrayList<>();
	private final Queue<Answer> answers = new ConcurrentLinkedQueue<>();

	private record Recorded(String method, String path, String query, Headers headers, String body) {
	}

	private record Answer(int status, String contentType, String body) {
	}

	@BeforeEach
	public void before() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", this::handle);
		server.start();
		endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + CONTEXT);
		api = new HttpSynapseApi(endpoint, HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build());
	}

	@AfterEach
	public void after() {
		server.stop(0);
	}

	// the stub Synapse: records each request and gives the next queued answer
	private void handle(HttpExchange exchange) throws IOException {
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		recorded.add(new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(),
				exchange.getRequestURI().getRawQuery(), exchange.getRequestHeaders(), body));
		Answer answer = answers.poll();
		if (answer == null) {
			answer = new Answer(500, "text/plain", "no answer stubbed");
		}
		byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", answer.contentType());
		exchange.sendResponseHeaders(answer.status(), bytes.length == 0 ? -1 : bytes.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}

	private void answer(int status, String contentType, String body) {
		answers.add(new Answer(status, contentType, body));
	}

	private Recorded onlyRequest() {
		assertEquals(1, recorded.size());
		return recorded.get(0);
	}

	private static void assertGet(Recorded request, String path) {
		assertEquals("GET", request.method());
		assertEquals(path, request.path());
		assertNull(request.query());
		assertEquals("Bearer " + TOKEN, request.headers().getFirst("Authorization"));
		assertEquals(JSON, request.headers().getFirst("Accept"));
		assertEquals("", request.body());
	}

	@Test
	public void testGetMyProfile() {
		answer(200, JSON, """
				{"ownerId": "3350396", "userName": "researcher", "firstName": "Rita", "createdOn": "2026-10-01T00:00:00.000Z"}""");

		// call under test
		UserProfileInfo profile = api.getMyProfile(TOKEN);

		assertEquals(new UserProfileInfo("3350396", "researcher"), profile);
		assertGet(onlyRequest(), REPO + "/userProfile");
	}

	@Test
	public void testGetMyProfileWithInvalidToken() {
		answer(401, JSON, """
				{"concreteType": "org.sagebionetworks.repo.model.ErrorResponse", "reason": "Invalid access token"}""");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getMyProfile(TOKEN);
		});

		assertEquals(401, e.getStatusCode());
		assertEquals("Invalid access token", e.getReason());
		assertFalse(e.getMessage().contains(TOKEN));
		assertGet(onlyRequest(), REPO + "/userProfile");
	}

	@Test
	public void testGetMyProfileWithUnsendableToken() {
		String token = TOKEN + "\u0001";

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getMyProfile(token);
		});

		assertEquals(401, e.getStatusCode());
		assertFalse(e.getMessage().contains(TOKEN));
		assertNull(e.getCause());
		assertTrue(recorded.isEmpty());
	}

	@Test
	public void testGetMyProfileWithRequestTimeout() throws Exception {
		api = new HttpSynapseApi(endpoint, mockHttp);
		when(mockHttp.send(requestCaptor.capture(), any(BodyHandler.class))).thenReturn(mockResponse);
		when(mockResponse.statusCode()).thenReturn(200);
		when(mockResponse.body()).thenReturn("""
				{"ownerId": "3350396", "userName": "researcher"}""");

		// call under test
		api.getMyProfile(TOKEN);

		assertEquals(Optional.of(HttpSynapseApi.REQUEST_TIMEOUT), requestCaptor.getValue().timeout());
		assertEquals(30, HttpSynapseApi.REQUEST_TIMEOUT.toSeconds());
	}

	@Test
	public void testGetMyProfileWithUnreachableSynapse() {
		server.stop(0);

		UncheckedIOException e = assertThrows(UncheckedIOException.class, () -> {
			// call under test
			api.getMyProfile(TOKEN);
		});

		assertFalse(e.getMessage().contains(TOKEN));
	}

	@Test
	public void testConstructorWithTrailingSlash() {
		api = new HttpSynapseApi(URI.create(endpoint + "/"),
				HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build());
		answer(200, JSON, """
				{"ownerId": "3350396", "userName": "researcher"}""");

		// call under test
		api.getMyProfile(TOKEN);

		assertGet(onlyRequest(), REPO + "/userProfile");
	}

	@Test
	public void testLookupChild() {
		answer(200, JSON, """
				{"id": "syn4444"}""");

		// call under test
		Optional<String> child = api.lookupChild(TOKEN, "syn3333", "données participants.csv");

		assertEquals(Optional.of("syn4444"), child);
		Recorded request = onlyRequest();
		assertEquals("POST", request.method());
		assertEquals(REPO + "/entity/child", request.path());
		assertNull(request.query());
		assertEquals("Bearer " + TOKEN, request.headers().getFirst("Authorization"));
		assertEquals(JSON, request.headers().getFirst("Accept"));
		assertEquals("application/json; charset=UTF-8", request.headers().getFirst("Content-Type"));
		assertEquals(new JSONObject("""
				{"parentId": "syn3333", "entityName": "données participants.csv"}""").toMap(),
				new JSONObject(request.body()).toMap());
	}

	@Test
	public void testLookupChildWithNullParent() {
		answer(200, JSON, """
				{"id": "syn3333"}""");

		// call under test
		Optional<String> project = api.lookupChild(TOKEN, null, "Demo project");

		assertEquals(Optional.of("syn3333"), project);
		assertEquals(new JSONObject("""
				{"entityName": "Demo project"}""").toMap(), new JSONObject(onlyRequest().body()).toMap());
	}

	@Test
	public void testLookupChildWithNotFound() {
		answer(404, JSON, """
				{"concreteType": "org.sagebionetworks.repo.model.ErrorResponse", "reason": "Entity not found"}""");

		// call under test
		Optional<String> child = api.lookupChild(TOKEN, "syn3333", "missing.csv");

		assertEquals(Optional.empty(), child);
		assertEquals(REPO + "/entity/child", onlyRequest().path());
	}

	@Test
	public void testLookupChildWithForbidden() {
		answer(403, JSON, FORBIDDEN_JSON);

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.lookupChild(TOKEN, "syn3333", "participants.csv");
		});

		assertEquals(403, e.getStatusCode());
		assertEquals("You lack READ access to the requested entity.", e.getReason());
		assertEquals(1, recorded.size());
	}

	@Test
	public void testGetEntity() {
		answer(200, JSON, FILE_ENTITY_JSON);

		// call under test
		EntityInfo entity = api.getEntity(TOKEN, "syn4444", null);

		assertEquals(new EntityInfo("syn4444", EntityInfo.FILE_ENTITY, "participants.csv", "syn3333", 3L, "5555",
				Instant.parse("2026-10-27T15:04:05.123Z")), entity);
		assertGet(onlyRequest(), REPO + "/entity/syn4444");
	}

	@Test
	public void testGetEntityWithVersion() {
		answer(200, JSON, FILE_ENTITY_JSON.replace("\"versionNumber\": 3", "\"versionNumber\": 2"));

		// call under test
		EntityInfo entity = api.getEntity(TOKEN, "syn4444", 2L);

		assertEquals(2L, entity.versionNumber());
		assertGet(onlyRequest(), REPO + "/entity/syn4444/version/2");
	}

	@Test
	public void testGetEntityWithProject() {
		answer(200, JSON, """
				{
					"name": "Demo project",
					"id": "syn3333",
					"etag": "6f0e6a8c-9a7e-4b52-8d0b-3b8f1f4d2c11",
					"modifiedOn": "2026-10-01T08:30:00.000Z",
					"parentId": "syn4489",
					"concreteType": "org.sagebionetworks.repo.model.Project"
				}""");

		// call under test
		EntityInfo entity = api.getEntity(TOKEN, "syn3333", null);

		assertEquals(new EntityInfo("syn3333", EntityInfo.PROJECT, "Demo project", "syn4489", null, null,
				Instant.parse("2026-10-01T08:30:00.000Z")), entity);
	}

	@Test
	public void testGetEntityWithAnonymous() {
		answer(200, JSON, FILE_ENTITY_JSON);

		// call under test
		EntityInfo entity = api.getEntity(null, "syn4444", null);

		assertEquals("syn4444", entity.id());
		Recorded request = onlyRequest();
		assertEquals(REPO + "/entity/syn4444", request.path());
		assertFalse(request.headers().containsKey("Authorization"));
		assertEquals(JSON, request.headers().getFirst("Accept"));
	}

	@Test
	public void testGetEntityWithIdNeedingEncoding() {
		answer(200, JSON, FILE_ENTITY_JSON);

		// call under test
		api.getEntity(TOKEN, "syn 44/44?x", null);

		assertEquals(REPO + "/entity/syn%2044%2F44%3Fx", onlyRequest().path());
	}

	@Test
	public void testGetEntityWithNonJsonError() {
		answer(502, "text/html", "<html><body>Bad Gateway</body></html>");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getEntity(TOKEN, "syn4444", null);
		});

		assertEquals(502, e.getStatusCode());
		assertEquals("<html><body>Bad Gateway</body></html>", e.getReason());
	}

	@Test
	public void testGetEntityWithJsonErrorWithoutReason() {
		answer(500, JSON, """
				{"errorCode": "UNKNOWN"}""");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getEntity(TOKEN, "syn4444", null);
		});

		assertEquals(500, e.getStatusCode());
		assertEquals("{\"errorCode\": \"UNKNOWN\"}", e.getReason());
	}

	@Test
	public void testGetEntityPath() {
		answer(200, JSON, """
				{"path": [
					{"name": "root", "id": "syn4489", "type": "org.sagebionetworks.repo.model.Folder", "benefactorId": 4489},
					{"name": "Demo project", "id": "syn3333", "type": "org.sagebionetworks.repo.model.Project", "benefactorId": 3333},
					{"name": "data", "id": "syn3334", "type": "org.sagebionetworks.repo.model.Folder", "benefactorId": 3333},
					{"name": "participants.csv", "id": "syn4444", "type": "org.sagebionetworks.repo.model.FileEntity", "versionNumber": 3}
				]}""");

		// call under test
		List<PathElement> path = api.getEntityPath(TOKEN, "syn4444");

		assertEquals(List.of(
				new PathElement("syn4489", "root", EntityInfo.FOLDER),
				new PathElement("syn3333", "Demo project", EntityInfo.PROJECT),
				new PathElement("syn3334", "data", EntityInfo.FOLDER),
				new PathElement("syn4444", "participants.csv", EntityInfo.FILE_ENTITY)), path);
		assertGet(onlyRequest(), REPO + "/entity/syn4444/path");
	}

	@Test
	public void testCanDownloadWithTrue() {
		answer(200, JSON, """
				{"canView": true, "canDownload": true, "canEdit": false, "ownerPrincipalId": 3350396}""");

		// call under test
		boolean canDownload = api.canDownload(TOKEN, "syn4444");

		assertTrue(canDownload);
		assertGet(onlyRequest(), REPO + "/entity/syn4444/permissions");
	}

	@Test
	public void testCanDownloadWithFalse() {
		answer(200, JSON, """
				{"canView": true, "canDownload": false, "canEdit": false, "ownerPrincipalId": 3350396}""");

		// call under test
		boolean canDownload = api.canDownload(TOKEN, "syn4444");

		assertFalse(canDownload);
	}

	private static final String FILE_HANDLES_JSON = """
			{"list": [
				{
					"concreteType": "org.sagebionetworks.repo.model.file.S3FileHandle",
					"id": "5556",
					"contentType": "image/png",
					"contentMd5": "1f3870be274f6c49b3e31a0c6728957f",
					"contentSize": 2048,
					"fileName": "preview.png",
					"isPreview": true
				},
				{
					"concreteType": "org.sagebionetworks.repo.model.file.S3FileHandle",
					"id": "5555",
					"contentType": "text/csv",
					"contentMd5": "8d777f385d3dfec8815d20f7496026dc",
					"contentSize": 1048576,
					"fileName": "participants.csv",
					"previewId": "5556",
					"bucketName": "proddata.sagebase.org",
					"key": "3350396/1b2c/participants.csv"
				}
			]}""";

	@Test
	public void testGetFileHandle() {
		answer(200, JSON, FILE_HANDLES_JSON);

		// call under test
		FileHandleInfo handle = api.getFileHandle(TOKEN, "syn4444", null, "5555");

		assertEquals(new FileHandleInfo("5555", 1048576L, "8d777f385d3dfec8815d20f7496026dc", "text/csv",
				"participants.csv"), handle);
		assertGet(onlyRequest(), REPO + "/entity/syn4444/filehandles");
	}

	@Test
	public void testGetFileHandleWithVersion() {
		answer(200, JSON, FILE_HANDLES_JSON);

		// call under test
		FileHandleInfo handle = api.getFileHandle(TOKEN, "syn4444", 3L, "5556");

		assertEquals(new FileHandleInfo("5556", 2048L, "1f3870be274f6c49b3e31a0c6728957f", "image/png",
				"preview.png"), handle);
		assertGet(onlyRequest(), REPO + "/entity/syn4444/version/3/filehandles");
	}

	@Test
	public void testGetFileHandleWithMissingHandle() {
		answer(200, JSON, FILE_HANDLES_JSON);

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getFileHandle(TOKEN, "syn4444", 3L, "9999");
		});

		assertEquals(404, e.getStatusCode());
		assertEquals("File handle 9999 is not the file of syn4444 version 3", e.getReason());
	}

	@Test
	public void testGetFileHandleWithForbidden() {
		answer(403, JSON, FORBIDDEN_JSON);

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getFileHandle(TOKEN, "syn4444", null, "5555");
		});

		assertEquals(403, e.getStatusCode());
		assertEquals("You lack READ access to the requested entity.", e.getReason());
	}

	@Test
	public void testGetDataFileHandleWithPreviewListedFirst() {
		answer(200, JSON, FILE_HANDLES_JSON);

		// call under test
		FileHandleInfo handle = api.getDataFileHandle(TOKEN, "syn4444");

		assertEquals(new FileHandleInfo("5555", 1048576L, "8d777f385d3dfec8815d20f7496026dc", "text/csv",
				"participants.csv"), handle);
		assertGet(onlyRequest(), REPO + "/entity/syn4444/filehandles");
	}

	@Test
	public void testGetDataFileHandleWithOnlyPreview() {
		answer(200, JSON, """
				{"list": [{"id": "5556", "contentSize": 2048, "fileName": "preview.png", "isPreview": true}]}""");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getDataFileHandle(TOKEN, "syn4444");
		});

		assertEquals(404, e.getStatusCode());
		assertEquals("syn4444 has no file handle", e.getReason());
	}

	@Test
	public void testGetDataFileHandleWithForbidden() {
		answer(403, JSON, FORBIDDEN_JSON);

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getDataFileHandle(TOKEN, "syn4444");
		});

		assertEquals(403, e.getStatusCode());
		assertEquals(1, recorded.size());
	}

	@Test
	public void testGetEntityIdForAlias() {
		answer(200, JSON, """
				{"id": "syn3333"}""");

		// call under test
		Optional<String> projectId = api.getEntityIdForAlias(TOKEN, "tier4_controlled");

		assertEquals(Optional.of("syn3333"), projectId);
		assertGet(onlyRequest(), REPO + "/entity/alias/tier4_controlled");
	}

	@Test
	public void testGetEntityIdForAliasWithNotFound() {
		answer(404, JSON, """
				{"concreteType": "org.sagebionetworks.repo.model.ErrorResponse",
				 "reason": "Did not find a match for alias: tier9"}""");

		// call under test
		Optional<String> projectId = api.getEntityIdForAlias(TOKEN, "tier9");

		assertEquals(Optional.empty(), projectId);
		assertGet(onlyRequest(), REPO + "/entity/alias/tier9");
	}

	@Test
	public void testGetEntityIdForAliasWithUnauthorized() {
		answer(401, JSON, """
				{"concreteType": "org.sagebionetworks.repo.model.ErrorResponse", "reason": "Invalid access token"}""");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getEntityIdForAlias(TOKEN, "tier4");
		});

		assertEquals(401, e.getStatusCode());
		assertEquals(1, recorded.size());
	}

	@Test
	public void testGetEntityIdForAliasWithAnonymous() {
		answer(200, JSON, """
				{"id": "syn3333"}""");

		// call under test
		api.getEntityIdForAlias(null, "tier1");

		assertNull(onlyRequest().headers().getFirst("Authorization"));
	}

	@Test
	public void testGetChildren() {
		answer(200, JSON, """
				{"page": [
					{"name": "data", "id": "syn200", "type": "org.sagebionetworks.repo.model.Folder",
					 "versionNumber": 1, "benefactorId": 3333, "modifiedOn": "2026-12-01T09:00:00.000Z"},
					{"name": "sample sheet.csv", "id": "syn300", "type": "org.sagebionetworks.repo.model.FileEntity",
					 "versionNumber": 2, "benefactorId": 3333, "modifiedOn": "2026-12-02T10:30:00.250Z"}
				], "nextPageToken": "50a50"}""");

		// call under test
		ChildrenPage page = api.getChildren(TOKEN, "syn3333", null);

		assertEquals(new ChildrenPage(List.of(
				new ChildInfo("syn200", "data", EntityInfo.FOLDER, Instant.parse("2026-12-01T09:00:00Z")),
				new ChildInfo("syn300", "sample sheet.csv", EntityInfo.FILE_ENTITY,
						Instant.parse("2026-12-02T10:30:00.250Z"))), "50a50"), page);
		Recorded request = onlyRequest();
		assertEquals("POST", request.method());
		assertEquals(REPO + "/entity/children", request.path());
		assertEquals("Bearer " + TOKEN, request.headers().getFirst("Authorization"));
		assertEquals("application/json; charset=UTF-8", request.headers().getFirst("Content-Type"));
		assertEquals(new JSONObject("""
				{"parentId": "syn3333", "includeTypes": ["folder", "file"], "sortBy": "NAME", "sortDirection": "ASC"}""")
				.toMap(), new JSONObject(request.body()).toMap());
	}

	@Test
	public void testGetChildrenWithNextPageToken() {
		answer(200, JSON, """
				{"page": []}""");

		// call under test
		ChildrenPage page = api.getChildren(TOKEN, "syn3333", "50a50");

		assertEquals(new ChildrenPage(List.of(), null), page);
		assertEquals("50a50", new JSONObject(onlyRequest().body()).getString("nextPageToken"));
	}

	@Test
	public void testGetChildrenWithForbidden() {
		answer(403, JSON, FORBIDDEN_JSON);

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getChildren(TOKEN, "syn3333", null);
		});

		assertEquals(403, e.getStatusCode());
		assertEquals("You lack READ access to the requested entity.", e.getReason());
	}

	@Test
	public void testGetDownloadUrl() {
		String presigned = "http://127.0.0.1:4566/proddata.sagebase.org/3350396/1b2c/participants.csv"
				+ "?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Expires=900&X-Amz-Signature=3f9a";
		answer(200, "text/plain", presigned + "\n");

		// call under test
		URI url = api.getDownloadUrl(TOKEN, "5555", "syn4444");

		assertEquals(URI.create(presigned), url);
		Recorded request = onlyRequest();
		assertEquals("GET", request.method());
		assertEquals(FILE + "/file/5555", request.path());
		assertEquals("fileAssociateType=FileEntity&fileAssociateId=syn4444&redirect=false", request.query());
		assertEquals("Bearer " + TOKEN, request.headers().getFirst("Authorization"));
		assertEquals(JSON, request.headers().getFirst("Accept"));
	}

	@Test
	public void testGetDownloadUrlWithForbidden() {
		answer(403, JSON, """
				{"concreteType": "org.sagebionetworks.repo.model.ErrorResponse", "reason": "You lack DOWNLOAD access to the requested entity."}""");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getDownloadUrl(TOKEN, "5555", "syn4444");
		});

		assertEquals(403, e.getStatusCode());
		assertEquals("You lack DOWNLOAD access to the requested entity.", e.getReason());
	}

	@Test
	public void testGetRequiredDownloadActions() {
		answer(200, JSON, """
				{"actions": [
					{"concreteType": "org.sagebionetworks.repo.model.download.MeetAccessRequirement", "accessRequirementId": 123},
					{"concreteType": "org.sagebionetworks.repo.model.download.EnableTwoFa", "accessRequirementId": 124},
					{"concreteType": "org.sagebionetworks.repo.model.download.RequestDownload", "benefactorId": 456},
					{
						"concreteType": "org.sagebionetworks.repo.model.download.AuthenticateWithIdentityProvider",
						"accessRequirementId": 789,
						"identityProviders": ["GOOGLE_OAUTH_2_0", "NIH_RESEARCHER_AUTH_SERVICE"]
					},
					{"concreteType": "org.sagebionetworks.repo.model.download.SignDocument", "version": "2", "documentId": 7}
				]}""");

		// call under test
		List<String> actions = api.getRequiredDownloadActions(TOKEN, "syn4444");

		assertEquals(List.of(
				"Meet access requirement 123 (accept its terms, or request access, in Synapse)",
				"Turn on two-factor authentication (required by access requirement 124)",
				"Ask for download permission on syn456",
				"Sign in to Synapse through Google or NIH RAS (required by access requirement 789)",
				"Complete the step Synapse requires: SignDocument (documentId 7, version 2)"), actions);
		assertGet(onlyRequest(), REPO + "/entity/syn4444/actions/download");
	}

	@Test
	public void testGetRequiredDownloadActionsWithNone() {
		answer(200, JSON, """
				{"actions": []}""");

		// call under test
		List<String> actions = api.getRequiredDownloadActions(TOKEN, "syn4444");

		assertEquals(List.of(), actions);
	}

	@Test
	public void testGetRequiredDownloadActionsWithUnauthorized() {
		answer(401, JSON, """
				{"reason": "Invalid access token"}""");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			api.getRequiredDownloadActions(TOKEN, "syn4444");
		});

		assertEquals(401, e.getStatusCode());
		assertEquals("Invalid access token", e.getReason());
	}

	@Test
	public void testGetMyProfileWithStaleConnection() throws Exception {
		api = new HttpSynapseApi(endpoint, mockHttp);
		when(mockHttp.send(any(HttpRequest.class), any(BodyHandler.class)))
				.thenThrow(new IOException("HTTP/1.1 header parser received no bytes")).thenReturn(mockResponse);
		when(mockResponse.statusCode()).thenReturn(200);
		when(mockResponse.body()).thenReturn("""
				{"ownerId": "3350396", "userName": "researcher"}""");

		// call under test
		UserProfileInfo profile = api.getMyProfile(TOKEN);

		assertEquals(new UserProfileInfo("3350396", "researcher"), profile);
		verify(mockHttp, times(2)).send(any(HttpRequest.class), any(BodyHandler.class));
	}

	@Test
	public void testGetMyProfileWithTimeoutIsNotRetried() throws Exception {
		api = new HttpSynapseApi(endpoint, mockHttp);
		when(mockHttp.send(any(HttpRequest.class), any(BodyHandler.class)))
				.thenThrow(new HttpTimeoutException("request timed out"));

		assertThrows(UncheckedIOException.class, () -> {
			// call under test
			api.getMyProfile(TOKEN);
		});

		verify(mockHttp, times(1)).send(any(HttpRequest.class), any(BodyHandler.class));
	}
}
