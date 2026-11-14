package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.doAnswer;

import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.http.JsonHttp;

import com.fasterxml.jackson.databind.JsonNode;

public class HttpSynapseAdminTest {

	static final String REPO = "http://backend:8080/services-repository-develop-SNAPSHOT/repo/v1";
	static final String FILE = "http://backend:8080/services-repository-develop-SNAPSHOT/file/v1";

	JsonHttp http;
	List<HttpRequest> sent = new ArrayList<>();
	List<String> bodies = new ArrayList<>();
	JsonHttp.Response answer = new JsonHttp.Response(200, "{}", Map.of());
	HttpSynapseAdmin admin;

	@BeforeEach
	public void before() {
		http = spy(new JsonHttp());
		doAnswer(i -> {
			HttpRequest r = i.getArgument(0);
			sent.add(r);
			bodies.add(body(r));
			return answer;
		}).when(http).send(any(HttpRequest.class));
		admin = new HttpSynapseAdmin(http, REPO, FILE, "tok");
	}

	/** The body a request would send. */
	static String body(HttpRequest r) {
		if (r.bodyPublisher().isEmpty()) {
			return null;
		}
		StringBuilder sb = new StringBuilder();
		r.bodyPublisher().get().subscribe(new Flow.Subscriber<ByteBuffer>() {
			public void onSubscribe(Flow.Subscription s) {
				s.request(Long.MAX_VALUE);
			}

			public void onNext(ByteBuffer b) {
				byte[] bytes = new byte[b.remaining()];
				b.get(bytes);
				sb.append(new String(bytes));
			}

			public void onError(Throwable t) {
			}

			public void onComplete() {
			}
		});
		return sb.toString();
	}

	@Test
	public void testCreateUserSignedFileHandle() throws Exception {
		answer = new JsonHttp.Response(200, "{\"id\":\"9001\"}", Map.of());

		// call under test
		String id = admin.createUserSignedFileHandle(new SynapseAdmin.NewFileHandle("7", "sandbox-project-100",
				"7/u/a.csv", 42, "a.csv", "text/csv", "0".repeat(32), 12));

		assertEquals("9001", id);
		HttpRequest r = sent.get(0);
		assertEquals("POST", r.method());
		assertEquals(REPO + "/admin/externalFileHandle/s3/userSigned", r.uri().toString());
		assertEquals("Bearer tok", r.headers().firstValue("Authorization").orElse(null));
		JsonNode b = JsonFiles.mapper().readTree(bodies.get(0));
		assertEquals("org.sagebionetworks.repo.model.file.S3FileHandle", b.get("concreteType").asText());
		assertEquals("7", b.get("createdBy").asText());
		assertEquals(42, b.get("storageLocationId").asLong());
		assertEquals("7/u/a.csv", b.get("key").asText());
	}

	@Test
	public void testSwap() throws Exception {
		admin.swapFileHandle("syn102", 2, "500", "9001");

		HttpRequest r = sent.get(0);
		assertEquals("PUT", r.method());
		assertEquals(REPO + "/entity/syn102/version/2/filehandle", r.uri().toString());
		JsonNode b = JsonFiles.mapper().readTree(bodies.get(0));
		assertEquals("500", b.get("oldFileHandleId").asText());
		assertEquals("9001", b.get("newFileHandleId").asText());
	}

	@Test
	public void testSwapConflict() {
		answer = new JsonHttp.Response(409, "{\"reason\":\"does not match\"}", Map.of());
		assertThrows(SynapseAdmin.ConflictException.class, () -> admin.swapFileHandle("syn102", 2, "500", "9001"));
		answer = new JsonHttp.Response(403, "{\"reason\":\"no\"}", Map.of());
		assertThrows(IllegalStateException.class, () -> admin.swapFileHandle("syn102", 2, "500", "9001"));
	}

	@Test
	public void testUploadDestinationAndVersion() {
		answer = new JsonHttp.Response(200, "{\"concreteType\":\"org.sagebionetworks.repo.model.file.UserSignedS3UploadDestination\","
				+ "\"bucket\":\"sandbox-project-100\",\"storageLocationId\":42}", Map.of());

		SynapseAdmin.UploadDestination d = admin.defaultUploadDestination("syn101");

		assertEquals(new SynapseAdmin.UploadDestination(
				"org.sagebionetworks.repo.model.file.UserSignedS3UploadDestination", "sandbox-project-100", 42L), d);
		assertEquals(true, d.isUserSigned());
		assertEquals(FILE + "/entity/syn101/uploadDestination", sent.get(0).uri().toString());

		answer = new JsonHttp.Response(200, "{\"dataFileHandleId\":\"9001\"}", Map.of());
		assertEquals("9001", admin.versionFileHandleId("syn102", 2));
		assertEquals(REPO + "/entity/syn102/version/2", sent.get(1).uri().toString());
	}

	@Test
	public void testMintAdminToken() {
		answer = new JsonHttp.Response(200, "{\"accessToken\":\"admintok\"}", Map.of());

		assertEquals("admintok", HttpSynapseAdmin.mintAdminToken(http, REPO, "admin", "admin", "1"));

		assertEquals(REPO + "/admin/user/1/token", sent.get(0).uri().toString());
		assertEquals(JsonHttp.basicAuth("admin", "admin"), sent.get(0).headers().firstValue("Authorization").orElse(null));
	}
}
