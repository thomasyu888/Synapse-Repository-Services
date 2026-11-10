package org.sagebionetworks.repo.manager.storagelocation.r2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Optional;
import java.util.Set;

import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.StackConfiguration;

@ExtendWith(MockitoExtension.class)
public class CloudflareTokenClientTest {

	private static final String TOKEN_ID = "65ead1442c2f1902e4394ff0801ab8db";
	private static final String ACCOUNT_A = "5a6355dcb8183786875f70f54da17015";
	private static final String ACCOUNT_B = "c6f0385635f2d7cd6dbab33653562fee";

	private static final R2Bucket SAGE_BUCKET = new R2Bucket(ACCOUNT_B, "us", "tyu-test");
	private static final R2Bucket LAB_BUCKET = new R2Bucket(ACCOUNT_A, "default", "svc-test-b");

	@Mock
	private HttpClient mockHttpClient;

	@Mock
	private HttpResponse<String> mockResponse;

	@Mock
	private StackConfiguration mockConfig;

	@Captor
	private ArgumentCaptor<HttpRequest> requestCaptor;

	@Captor
	private ArgumentCaptor<JSONObject> tokenCaptor;

	private CloudflareTokenClient client;

	@BeforeEach
	public void before() {
		client = new CloudflareTokenClient(mockHttpClient, mockConfig);
	}

	@Test
	public void testGetBuckets() {
		CloudflareTokenClient spyClient = spy(client);
		doReturn(newToken(SAGE_BUCKET.tokenResource(), LAB_BUCKET.tokenResource(), "com.cloudflare.api.account." + ACCOUNT_A))
				.when(spyClient).getToken();

		// call under test
		Set<R2Bucket> result = spyClient.getBuckets();

		assertEquals(Set.of(SAGE_BUCKET, LAB_BUCKET), result);
	}

	@Test
	public void testAddBucket() {
		CloudflareTokenClient spyClient = spy(client);
		doReturn(newToken(SAGE_BUCKET.tokenResource())).when(spyClient).getToken();
		doNothing().when(spyClient).updateToken(any());

		// call under test
		spyClient.addBucket(LAB_BUCKET);

		verify(spyClient).updateToken(tokenCaptor.capture());
		JSONObject resources = tokenCaptor.getValue().getJSONArray("policies").getJSONObject(0).getJSONObject("resources");
		assertEquals(Set.of(SAGE_BUCKET.tokenResource(), LAB_BUCKET.tokenResource()), resources.keySet());
	}

	@Test
	public void testAddBucketWithBucketAlreadyOnToken() {
		CloudflareTokenClient spyClient = spy(client);
		doReturn(newToken(SAGE_BUCKET.tokenResource())).when(spyClient).getToken();

		// call under test
		spyClient.addBucket(SAGE_BUCKET);

		verify(spyClient, never()).updateToken(any());
	}

	@Test
	public void testAddBucketWithNoBucketPolicy() {
		CloudflareTokenClient spyClient = spy(client);
		doReturn(newToken("com.cloudflare.api.account." + ACCOUNT_A)).when(spyClient).getToken();

		String message = assertThrows(IllegalStateException.class, () -> {
			// call under test
			spyClient.addBucket(LAB_BUCKET);
		}).getMessage();

		assertEquals("Synapse's R2 token has no policy on R2 buckets: create it with Object Read & Write on at least one bucket.", message);
		verify(spyClient, never()).updateToken(any());
	}

	@Test
	public void testRemoveBucket() {
		CloudflareTokenClient spyClient = spy(client);
		doReturn(newToken(SAGE_BUCKET.tokenResource(), LAB_BUCKET.tokenResource())).when(spyClient).getToken();
		doNothing().when(spyClient).updateToken(any());

		// call under test
		spyClient.removeBucket(LAB_BUCKET);

		verify(spyClient).updateToken(tokenCaptor.capture());
		JSONObject resources = tokenCaptor.getValue().getJSONArray("policies").getJSONObject(0).getJSONObject("resources");
		assertEquals(Set.of(SAGE_BUCKET.tokenResource()), resources.keySet());
	}

	@Test
	public void testRemoveBucketWithLastResource() {
		CloudflareTokenClient spyClient = spy(client);
		doReturn(newToken(LAB_BUCKET.tokenResource())).when(spyClient).getToken();

		// call under test
		spyClient.removeBucket(LAB_BUCKET);

		verify(spyClient, never()).updateToken(any());
	}

	@Test
	public void testRemoveBucketWithBucketNotOnToken() {
		CloudflareTokenClient spyClient = spy(client);
		doReturn(newToken(SAGE_BUCKET.tokenResource(), "com.cloudflare.edge.r2.bucket." + ACCOUNT_B + "_us_other")).when(spyClient).getToken();

		// call under test
		spyClient.removeBucket(LAB_BUCKET);

		verify(spyClient, never()).updateToken(any());
	}

	@Test
	public void testFindBucketPolicyWithDenyPolicy() {
		JSONObject token = newToken(SAGE_BUCKET.tokenResource());
		token.getJSONArray("policies").getJSONObject(0).put("effect", "deny");

		// call under test
		assertEquals(Optional.empty(), CloudflareTokenClient.findBucketPolicy(token));
	}

	@Test
	public void testCreateUpdateBody() {
		JSONObject token = newToken(SAGE_BUCKET.tokenResource())
				.put("id", TOKEN_ID)
				.put("issued_on", "2026-10-27T00:00:00Z")
				.put("modified_on", "2026-10-27T00:00:00Z")
				.put("expires_on", "2026-11-26T00:00:00Z")
				.put("condition", new JSONObject().put("request_ip", new JSONObject().put("in", new String[] { "10.0.0.0/8" })));

		// call under test
		JSONObject result = CloudflareTokenClient.createUpdateBody(token);

		assertEquals(Set.of("name", "status", "expires_on", "condition", "policies"), result.keySet());
		assertEquals("synapse-r2", result.getString("name"));
		assertEquals("2026-11-26T00:00:00Z", result.getString("expires_on"));
		JSONObject policy = result.getJSONArray("policies").getJSONObject(0);
		assertEquals(Set.of("effect", "resources", "permission_groups"), policy.keySet());
		assertEquals("allow", policy.getString("effect"));
		assertEquals(Set.of(SAGE_BUCKET.tokenResource()), policy.getJSONObject("resources").keySet());
		JSONObject group = policy.getJSONArray("permission_groups").getJSONObject(0);
		assertEquals(Set.of("id"), group.keySet());
		assertEquals("bf7481a1826f439697cb59a20b22293e", group.getString("id"));
	}

	@Test
	public void testGetToken() throws Exception {
		when(mockConfig.getR2AccessKeyId()).thenReturn(TOKEN_ID);
		when(mockConfig.getCloudflareApiToken()).thenReturn("api-token");
		when(mockHttpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(mockResponse);
		when(mockResponse.body()).thenReturn(new JSONObject().put("success", true).put("result", newToken(SAGE_BUCKET.tokenResource())).toString());

		// call under test
		JSONObject result = client.getToken();

		assertEquals("synapse-r2", result.getString("name"));
		verify(mockHttpClient).send(requestCaptor.capture(), any(HttpResponse.BodyHandler.class));
		HttpRequest request = requestCaptor.getValue();
		assertEquals("GET", request.method());
		assertEquals(URI.create("https://api.cloudflare.com/client/v4/user/tokens/" + TOKEN_ID), request.uri());
		assertEquals(Optional.of("Bearer api-token"), request.headers().firstValue("Authorization"));
	}

	@Test
	public void testGetTokenWithCloudflareError() throws Exception {
		when(mockConfig.getR2AccessKeyId()).thenReturn(TOKEN_ID);
		when(mockConfig.getCloudflareApiToken()).thenReturn("api-token");
		when(mockHttpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(mockResponse);
		when(mockResponse.body()).thenReturn("{\"success\":false,\"errors\":[{\"code\":9109,\"message\":\"Unauthorized to access requested resource\"}]}");

		String message = assertThrows(IllegalStateException.class, () -> {
			// call under test
			client.getToken();
		}).getMessage();

		assertTrue(message.startsWith("Cloudflare's API refused GET on Synapse's R2 token: "));
		assertTrue(message.contains("9109"));
		assertFalse(message.contains("api-token"));
	}

	@Test
	public void testGetTokenWithNonJsonAnswer() throws Exception {
		when(mockConfig.getR2AccessKeyId()).thenReturn(TOKEN_ID);
		when(mockConfig.getCloudflareApiToken()).thenReturn("api-token");
		when(mockHttpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(mockResponse);
		when(mockResponse.body()).thenReturn("<html>Bad gateway</html>");
		when(mockResponse.statusCode()).thenReturn(502);

		String message = assertThrows(IllegalStateException.class, () -> {
			// call under test
			client.getToken();
		}).getMessage();

		assertEquals("Cloudflare's API answered GET with status 502", message);
	}

	@Test
	public void testGetTokenWithIOException() throws Exception {
		when(mockConfig.getR2AccessKeyId()).thenReturn(TOKEN_ID);
		when(mockConfig.getCloudflareApiToken()).thenReturn("api-token");
		when(mockHttpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenThrow(new IOException("connection reset"));

		String message = assertThrows(IllegalStateException.class, () -> {
			// call under test
			client.getToken();
		}).getMessage();

		assertEquals("Could not reach Cloudflare's API: connection reset", message);
	}

	@Test
	public void testUpdateToken() throws Exception {
		when(mockConfig.getR2AccessKeyId()).thenReturn(TOKEN_ID);
		when(mockConfig.getCloudflareApiToken()).thenReturn("api-token");
		when(mockHttpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(mockResponse);
		when(mockResponse.body()).thenReturn(new JSONObject().put("success", true).put("result", newToken(SAGE_BUCKET.tokenResource())).toString());

		// call under test
		client.updateToken(newToken(SAGE_BUCKET.tokenResource()));

		verify(mockHttpClient).send(requestCaptor.capture(), any(HttpResponse.BodyHandler.class));
		HttpRequest request = requestCaptor.getValue();
		assertEquals("PUT", request.method());
		assertEquals(URI.create("https://api.cloudflare.com/client/v4/user/tokens/" + TOKEN_ID), request.uri());
		assertEquals(Optional.of("application/json"), request.headers().firstValue("Content-Type"));
		assertTrue(request.bodyPublisher().get().contentLength() > 0);
	}

	/**
	 * @return A token as Cloudflare's API returns it, with one policy listing the resources
	 */
	private static JSONObject newToken(String... resources) {
		JSONObject resourceMap = new JSONObject();
		for (String resource : resources) {
			resourceMap.put(resource, "*");
		}
		JSONObject group = new JSONObject().put("id", "bf7481a1826f439697cb59a20b22293e").put("name", "Workers R2 Storage Bucket Item Write");
		JSONObject policy = new JSONObject()
				.put("id", "f267e341f3dd4697bd3b9f71dd96247f")
				.put("effect", "allow")
				.put("resources", resourceMap)
				.put("permission_groups", new org.json.JSONArray().put(group));
		return new JSONObject()
				.put("name", "synapse-r2")
				.put("status", "active")
				.put("policies", new org.json.JSONArray().put(policy));
	}

}
