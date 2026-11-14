package org.sagebionetworks.identity.synapse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.testutil.FakeHttpServer;

public class HttpSynapseClientTest {

	FakeHttpServer server;
	HttpSynapseClient client;

	@BeforeEach
	public void before() throws Exception {
		server = new FakeHttpServer();
		client = new HttpSynapseClient(new JsonHttp(), server.url() + "/repo/v1/", null, null);
	}

	@AfterEach
	public void after() {
		server.close();
	}

	@Test
	public void testSibling() {
		assertEquals("http://b/x/auth/v1", HttpSynapseClient.sibling("http://b/x/repo/v1/", "auth"));
		assertThrows(IllegalArgumentException.class, () -> HttpSynapseClient.sibling("http://b/x", "auth"));
	}

	@Test
	public void testLogin2() {
		server.on("POST /auth/v1/login2", 201, "{\"accessToken\":\"tok\",\"acceptsTermsOfUse\":true}");
		assertEquals("tok", client.login2("alice", "pw"));
		FakeHttpServer.Recorded r = server.requests.get(0);
		assertEquals("{\"username\":\"alice\",\"password\":\"pw\"}", r.body());
		assertEquals(null, r.header("Authorization"));
	}

	@Test
	public void testLogin2TwoFactor() {
		server.on("POST /auth/v1/login2", 401,
				"{\"concreteType\":\"org.sagebionetworks.repo.model.auth.TwoFactorAuthErrorResponse\",\"reason\":\"2fa\",\"errorCode\":\"TWO_FA_REQUIRED\"}");
		SynapseClientException e = assertThrows(SynapseClientException.class, () -> client.login2("alice", "pw"));
		assertEquals(401, e.getStatus());
		assertEquals("TWO_FA_REQUIRED", e.getErrorCode());
		assertFalse(e.isUnavailable());
	}

	@Test
	public void testUserProfileUsesTheUsersToken() {
		server.on("GET /repo/v1/userProfile", 200, "{\"ownerId\":\"3350001\",\"userName\":\"alice\"}");
		assertEquals(new SynapseUserProfile("3350001", "alice"), client.getMyUserProfile("user-token"));
		assertEquals("Bearer user-token", server.requests.get(0).header("Authorization"));
	}

	@Test
	public void testPathPermissionsAndDestination() {
		server.on("GET /repo/v1/entity/syn9/path", 200, "{\"path\":[{\"id\":\"syn4489\",\"name\":\"root\",\"type\":\"org.sagebionetworks.repo.model.Folder\"},"
				+ "{\"id\":\"syn100\",\"name\":\"P\",\"type\":\"org.sagebionetworks.repo.model.Project\"},"
				+ "{\"id\":\"syn9\",\"name\":\"f.csv\",\"type\":\"org.sagebionetworks.repo.model.FileEntity\"}]}");
		server.on("GET /repo/v1/entity/syn9/permissions", 200, "{\"canDownload\":true,\"canUpload\":false,\"canView\":true}");
		server.on("GET /file/v1/entity/syn100/uploadDestination", 200,
				"{\"concreteType\":\"org.sagebionetworks.repo.model.file.UserSignedS3UploadDestination\",\"storageLocationId\":7,"
						+ "\"bucket\":\"sandbox-user-signed-data\",\"brokerUrl\":\"http://b\",\"keyPrefix\":\"100/3350001/\",\"uploadType\":\"S3\"}");

		List<PathEntry> path = client.getEntityPath("t", "syn9");
		assertEquals(3, path.size());
		assertEquals("100", path.get(1).numericId());
		assertTrue(path.get(1).isContainer());
		assertFalse(path.get(2).isContainer());

		EntityPermissions p = client.getEntityPermissions("t", "syn9");
		assertTrue(p.canDownload());
		assertFalse(p.canUpload());

		UploadDestination d = client.getDefaultUploadDestination("t", "syn100");
		assertTrue(d.isUserSigned());
		assertEquals(7L, d.storageLocationId());
		assertEquals("sandbox-user-signed-data", d.bucket());
		assertEquals(null, d.baseKey());
		assertEquals(null, d.roleArn());
	}

	@Test
	public void testErrorsCarryStatus() {
		server.on("GET /repo/v1/entity/syn9/permissions", 403, "{\"reason\":\"no\"}");
		SynapseClientException e = assertThrows(SynapseClientException.class, () -> client.getEntityPermissions("t", "syn9"));
		assertEquals(403, e.getStatus());
		assertEquals("no", e.getMessage());
		// The call as a template: no entity id, no token.
		assertEquals("GET /entity/{id}/permissions", e.getEndpoint());
		assertTrue(e.getElapsed() != null && !e.getElapsed().isNegative());
		assertTrue(e.describe().startsWith("Synapse GET /entity/{id}/permissions answered 403 after "), e.describe());
		assertTrue(e.describe().endsWith(": no"), e.describe());
	}

	@Test
	public void testServerErrorNamesTheCall() {
		server.on("GET /file/v1/entity/syn100/uploadDestination", 503, "{\"reason\":\"overloaded\"}");
		SynapseClientException e = assertThrows(SynapseClientException.class,
				() -> client.getDefaultUploadDestination("user-token", "syn100"));
		assertTrue(e.isUnavailable());
		assertFalse(e.isTimeout());
		assertEquals("GET /file/v1/entity/{id}/uploadDestination", e.getEndpoint());
		assertFalse(e.describe().contains("user-token"), e.describe());
	}

	@Test
	public void testTimeoutNamesTheCallAndTheWait() {
		server.on("GET /repo/v1/entity/syn9/path", 200, "{\"path\":[]}");
		server.delayMillis = 1500;
		HttpSynapseClient slow = new HttpSynapseClient(new JsonHttp(HttpClient.newHttpClient(), Duration.ofMillis(300)),
				server.url() + "/repo/v1", null, null);
		SynapseClientException e = assertThrows(SynapseClientException.class, () -> slow.getEntityPath("user-token", "syn9"));
		assertEquals(0, e.getStatus());
		assertTrue(e.isUnavailable());
		assertTrue(e.isTimeout());
		assertTrue(e.getElapsed().toMillis() >= 300, e.getElapsed().toString());
		assertTrue(e.describe().matches("Synapse GET /entity/\\{id\\}/path timed out after [0-9.]+s"), e.describe());
		assertFalse(e.describe().contains("user-token"), e.describe());
	}

	@Test
	public void testUnreachable() {
		HttpSynapseClient down = new HttpSynapseClient(new JsonHttp(), "http://127.0.0.1:1/repo/v1", null, null);
		SynapseClientException e = assertThrows(SynapseClientException.class, () -> down.getMyUserProfile("t"));
		assertTrue(e.isUnavailable());
		assertFalse(e.isTimeout());
		assertTrue(e.describe().startsWith("Synapse GET /userProfile failed after "), e.describe());
	}

	@Test
	public void testDescribeSeconds() {
		assertEquals("15s", SynapseClientException.seconds(Duration.ofMillis(15_020)));
		assertEquals("2.1s", SynapseClientException.seconds(Duration.ofMillis(2_090)));
		assertEquals("0s", SynapseClientException.seconds(Duration.ofMillis(10)));
		// Without the call's context, as tests and older callers build it.
		assertEquals("Synapse answered 401: bad", new SynapseClientException(401, "bad", null).describe());
	}

	@Test
	public void testSynapseIds() {
		assertEquals("123", SynapseIds.numeric("syn123"));
		assertEquals("123", SynapseIds.numeric("SYN123"));
		assertEquals("123", SynapseIds.numeric("123"));
		assertFalse(SynapseIds.isEntityId("syn12a"));
		assertFalse(SynapseIds.isEntityId("../admin"));
	}
}
