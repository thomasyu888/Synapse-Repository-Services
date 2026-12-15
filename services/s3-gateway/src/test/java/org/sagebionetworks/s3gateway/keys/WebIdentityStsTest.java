package org.sagebionetworks.s3gateway.keys;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.s3gateway.keys.KeyVault.IssuedKey;
import org.sagebionetworks.s3gateway.keys.WebIdentitySts.StsError;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;
import org.sagebionetworks.s3gateway.synapse.UserProfileInfo;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

@ExtendWith(MockitoExtension.class)
public class WebIdentityStsTest {

	private static final String XMLNS = "https://sts.amazonaws.com/doc/2011-06-15/";
	private static final Instant NOW = Instant.parse("2026-12-12T12:00:00Z");
	private static final String TOKEN = TokenCheckTest.token("view", "download");
	private static final String SESSION = "researcher";
	private static final String LAUNCHER = "100001";
	private static final UserProfileInfo RESEARCHER = new UserProfileInfo("3350396", "researcher");
	private static final IssuedKey KEY = new IssuedKey("SYN2sealed", "the-secret");

	@Mock
	private KeyVault mockVault;
	@Mock
	private SynapseApi mockApi;

	private KeyServer keyServer;
	private HttpClient client;

	@BeforeEach
	public void before() throws IOException {
		keyServer = new KeyServer(new InetSocketAddress("127.0.0.1", 0), mockVault, mockApi,
				new TokenCheck(Set.of(LAUNCHER)), Clock.fixed(NOW, ZoneOffset.UTC));
		keyServer.start();
		client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
	}

	@AfterEach
	public void after() {
		keyServer.stop();
	}

	@Test
	public void testAssumeRoleWithWebIdentity() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(RESEARCHER);
		when(mockVault.issue(TOKEN, NOW.plusSeconds(3600))).thenReturn(KEY);

		// call under test
		HttpResponse<String> response = post(params());

		assertEquals(200, response.statusCode());
		assertEquals(Optional.of("text/xml"), response.headers().firstValue("Content-Type"));
		assertEquals(Optional.of("no-store"), response.headers().firstValue("Cache-Control"));
		Element root = xml(response.body());
		assertEquals("AssumeRoleWithWebIdentityResponse", root.getLocalName());
		Map<String, String> expected = new LinkedHashMap<>();
		expected.put("AccessKeyId", "SYN2sealed");
		expected.put("SecretAccessKey", "the-secret");
		// empty, so that clients send no x-amz-security-token
		expected.put("SessionToken", "");
		expected.put("Expiration", "2026-12-12T13:00:00Z");
		expected.put("SubjectFromWebIdentityToken", "3350396");
		expected.put("Arn", "arn:aws:sts::000000000000:assumed-role/synapse-gateway/" + SESSION);
		expected.put("AssumedRoleId", "synapse-3350396:" + SESSION);
		expected.put("Provider", "synapse");
		Map<String, String> actual = new LinkedHashMap<>();
		for (String name : expected.keySet()) {
			actual.put(name, text(root, name));
		}
		assertEquals(expected, actual);
		assertTrue(text(root, "RequestId").matches("[0-9a-f-]{36}"), text(root, "RequestId"));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithUserIdAsSessionName() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(RESEARCHER);
		when(mockVault.issue(TOKEN, NOW.plusSeconds(3600))).thenReturn(KEY);

		// call under test
		HttpResponse<String> response = post(params("RoleSessionName", "3350396"));

		assertEquals(200, response.statusCode());
		assertEquals("arn:aws:sts::000000000000:assumed-role/synapse-gateway/3350396",
				text(xml(response.body()), "Arn"));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithUserNameInOtherCase() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(RESEARCHER);
		when(mockVault.issue(TOKEN, NOW.plusSeconds(3600))).thenReturn(KEY);

		// call under test
		HttpResponse<String> response = post(params("RoleSessionName", "Researcher"));

		assertEquals(200, response.statusCode());
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithSessionNameBotocoreMakesUp() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(RESEARCHER);

		// call under test
		HttpResponse<String> response = post(params("RoleSessionName", "botocore-session-1797147562"));

		assertEquals(error(400, "ValidationError", "RoleSessionName must be your Synapse user name, researcher, or"
				+ " ID, 3350396: add role_session_name = researcher to the AWS profile, so that AWS clients keep each"
				+ " user's keys apart"), reply(response));
		verify(mockVault, never()).issue(anyString(), any(Instant.class));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithOtherUsersName() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(RESEARCHER);

		// call under test
		HttpResponse<String> response = post(params("RoleSessionName", "dana"));

		assertEquals("ValidationError", reply(response).code());
		verify(mockVault, never()).issue(anyString(), any(Instant.class));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithTokenFileNewline() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(RESEARCHER);
		when(mockVault.issue(TOKEN, NOW.plusSeconds(3600))).thenReturn(KEY);

		// call under test
		HttpResponse<String> response = post(params("WebIdentityToken", TOKEN + "\n"));

		// Synapse sees, and the key seals, the token without the newline its file ended in
		assertEquals(200, response.statusCode());
		assertEquals("SYN2sealed", text(xml(response.body()), "AccessKeyId"));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithTokenOfWhitespace() throws Exception {
		// call under test
		HttpResponse<String> response = post(params("WebIdentityToken", " \r\n\t "));

		assertEquals(error(400, "ValidationError", "Value at 'webIdentityToken' failed to satisfy constraint:"
				+ " Member must have length between 4 and 20000"), reply(response));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithDurationAtItsLimits() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(RESEARCHER);
		when(mockVault.issue(TOKEN, NOW.plusSeconds(900))).thenReturn(KEY);
		when(mockVault.issue(TOKEN, NOW.plusSeconds(43200))).thenReturn(KEY);

		// call under test
		HttpResponse<String> shortest = post(params("DurationSeconds", "900"));
		HttpResponse<String> longest = post(params("DurationSeconds", "43200"));

		assertEquals("2026-12-12T12:15:00Z", text(xml(shortest.body()), "Expiration"));
		assertEquals("2026-12-13T00:00:00Z", text(xml(longest.body()), "Expiration"));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithDurationOutOfRange() throws Exception {
		Map<String, StsReply> cases = new LinkedHashMap<>();
		cases.put("899", error(400, "ValidationError", "Value at 'durationSeconds' failed to satisfy constraint:"
				+ " Member must have value greater than or equal to 900"));
		cases.put("43201", error(400, "ValidationError",
				"The requested DurationSeconds exceeds the MaxSessionDuration set for this role (43200 seconds)"));
		cases.put("an hour", error(400, "ValidationError", "DurationSeconds must be a whole number of seconds"));
		for (Map.Entry<String, StsReply> c : cases.entrySet()) {
			// call under test
			HttpResponse<String> response = post(params("DurationSeconds", c.getKey()));

			assertEquals(c.getValue(), reply(response), c.getKey());
		}
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithTokenSynapseRefuses() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenThrow(new SynapseApiException(401, "Invalid access token"));

		// call under test
		HttpResponse<String> response = post(params());

		assertEquals(error(400, "InvalidIdentityToken", "Synapse refused the token: Invalid access token"),
				reply(response));
		verify(mockVault, never()).issue(anyString(), any(Instant.class));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithTokenSynapseForbids() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenThrow(new SynapseApiException(403, null));

		// call under test
		HttpResponse<String> response = post(params());

		assertEquals(error(400, "InvalidIdentityToken", "Synapse refused the token: HTTP 403"), reply(response));
		verify(mockVault, never()).issue(anyString(), any(Instant.class));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithTokenOfOtherScopes() throws Exception {
		String token = TokenCheckTest.token("view", "download", "modify", "authorize");
		when(mockApi.getMyProfile(token)).thenReturn(RESEARCHER);

		// call under test
		HttpResponse<String> response = post(params("WebIdentityToken", token));

		assertEquals(error(403, "AccessDenied",
				"This token also has the scopes modify, authorize. " + TokenCheck.HOW_TO), reply(response));
		verify(mockVault, never()).issue(anyString(), any(Instant.class));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithListedAppToken() throws Exception {
		// a launcher's token, narrowed to view and download when it refreshed
		String token = TokenCheckTest.appToken(LAUNCHER, "download", "view");
		when(mockApi.getMyProfile(token)).thenReturn(RESEARCHER);
		when(mockVault.issue(token, NOW.plusSeconds(3600))).thenReturn(KEY);

		// call under test
		HttpResponse<String> response = post(params("WebIdentityToken", token, "RoleSessionName", "3350396"));

		assertEquals(200, response.statusCode());
		assertEquals("SYN2sealed", text(xml(response.body()), "AccessKeyId"));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithAppNotListed() throws Exception {
		String token = TokenCheckTest.appToken("100002", "view", "download");
		when(mockApi.getMyProfile(token)).thenReturn(RESEARCHER);

		// call under test
		HttpResponse<String> response = post(params("WebIdentityToken", token));

		assertEquals(error(403, "AccessDenied", "This token belongs to the Synapse app 100002, which this gateway does"
				+ " not give S3 keys to. " + TokenCheck.HOW_TO), reply(response));
		verify(mockVault, never()).issue(anyString(), any(Instant.class));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithSynapseServerError() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenThrow(new SynapseApiException(503, "Synapse is down for maintenance"));

		// call under test
		HttpResponse<String> response = post(params());

		assertEquals(error(400, "IDPCommunicationError", "Synapse answered 503: Synapse is down for maintenance"),
				reply(response));
		verify(mockVault, never()).issue(anyString(), any(Instant.class));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithSynapseUnreachable() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenThrow(new UncheckedIOException(new IOException("Connection refused")));

		// call under test
		HttpResponse<String> response = post(params());

		assertEquals(error(400, "IDPCommunicationError", "Synapse could not be reached"), reply(response));
		verify(mockVault, never()).issue(anyString(), any(Instant.class));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithVaultFailure() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(RESEARCHER);
		when(mockVault.issue(TOKEN, NOW.plusSeconds(3600)))
				.thenThrow(new IllegalStateException("AES-GCM is unavailable"));

		// call under test
		HttpResponse<String> response = post(params());

		assertEquals(new StsReply(500, "Receiver", "InternalFailure", "The gateway could not issue a key"),
				reply(response));
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithOtherRole() throws Exception {
		// call under test
		HttpResponse<String> response = post(params("RoleArn", "arn:aws:iam::123456789012:role/data-readers"));

		assertEquals(error(403, "AccessDenied", "Not authorized to perform sts:AssumeRoleWithWebIdentity on"
				+ " arn:aws:iam::123456789012:role/data-readers: this gateway has one role,"
				+ " arn:aws:iam::000000000000:role/synapse-gateway, and what it grants is what Synapse lets you do"),
				reply(response));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithParameterMissing() throws Exception {
		for (String[] missing : new String[][] { { "RoleArn", "roleArn" }, { "RoleSessionName", "roleSessionName" },
				{ "WebIdentityToken", "webIdentityToken" } }) {
			Map<String, String> params = params();
			params.remove(missing[0]);

			// call under test
			HttpResponse<String> response = post(params);

			assertEquals(error(400, "ValidationError", "1 validation error detected: Value null at '" + missing[1]
					+ "' failed to satisfy constraint: Member must not be null"), reply(response), missing[0]);
		}
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithSessionNameMalformed() throws Exception {
		for (String name : new String[] { "x", "a".repeat(65), "has space", "semi;colon" }) {
			// call under test
			HttpResponse<String> response = post(params("RoleSessionName", name));

			assertEquals(error(400, "ValidationError", "Value at 'roleSessionName' failed to satisfy constraint:"
					+ " Member must be 2 to 64 characters of [\\w+=,.@-]"), reply(response), name);
		}
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithTokenLengthOutOfRange() throws Exception {
		for (String token : new String[] { "abc", "a".repeat(20001) }) {
			// call under test
			HttpResponse<String> response = post(params("WebIdentityToken", token));

			assertEquals(error(400, "ValidationError", "Value at 'webIdentityToken' failed to satisfy constraint:"
					+ " Member must have length between 4 and 20000"), reply(response));
		}
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testAssumeRoleWithWebIdentityWithSessionPolicy() throws Exception {
		// call under test
		HttpResponse<String> response = post(params("Policy", "{\"Version\":\"2012-10-17\",\"Statement\":[]}"));

		assertEquals(error(400, "ValidationError", "Unsupported parameter: Policy. Synapse's own permissions limit"
				+ " these keys; no session policy narrows them"), reply(response));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostWithActionMissing() throws Exception {
		Map<String, String> params = params();
		params.remove("Action");

		// call under test
		HttpResponse<String> response = post(params);

		assertEquals(error(400, "MissingAction", "Missing Action"), reply(response));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostWithOtherAction() throws Exception {
		// call under test
		HttpResponse<String> response = post(params("Action", "GetCallerIdentity"));

		assertEquals(error(400, "InvalidAction", "Could not find operation GetCallerIdentity for version 2011-06-15:"
				+ " this endpoint answers AssumeRoleWithWebIdentity of version 2011-06-15 only"), reply(response));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostWithOtherVersion() throws Exception {
		// call under test
		HttpResponse<String> response = post(params("Version", "2099-01-01"));

		assertEquals("InvalidAction", reply(response).code());
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostWithActionToEscape() throws Exception {
		// call under test
		HttpResponse<String> response = post(params("Action", "<Assume&Role>"));

		// the reply is still XML, with the action in it as text
		assertEquals(error(400, "InvalidAction", "Could not find operation <Assume&Role> for version 2011-06-15:"
				+ " this endpoint answers AssumeRoleWithWebIdentity of version 2011-06-15 only"), reply(response));
	}

	@Test
	public void testPostWithActionNotPrintable() throws Exception {
		// call under test
		HttpResponse<String> response = post(params("Action", "Assume\u0001Role"));

		assertEquals(error(400, "InvalidAction", "Could not find operation (not shown) for version 2011-06-15:"
				+ " this endpoint answers AssumeRoleWithWebIdentity of version 2011-06-15 only"), reply(response));
	}

	@Test
	public void testPostWithParameterTwice() throws Exception {
		String body = form(params()) + "&RoleArn=" + URLEncoder.encode(WebIdentitySts.ROLE_ARN, UTF_8);

		// call under test
		HttpResponse<String> response = post(body);

		assertEquals(error(400, "ValidationError", "The parameter RoleArn appears more than once"), reply(response));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostWithBodyNotUrlEncoded() throws Exception {
		// call under test
		HttpResponse<String> response = post(form(params()) + "&Bad=%zz");

		assertEquals(error(400, "ValidationError", "The form body is not URL-encoded"), reply(response));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostWithBodyTooLarge() throws Exception {
		// call under test
		HttpResponse<String> response = post(form(params()) + "&Pad=" + "x".repeat(64 * 1024));

		assertEquals(error(400, "ValidationError", "The request body is larger than 65536 bytes"), reply(response));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostWithEmptyBody() throws Exception {
		// call under test
		HttpResponse<String> response = post("");

		assertEquals(error(400, "MissingAction", "Missing Action"), reply(response));
	}

	@Test
	public void testGetWithParametersInQuery() throws Exception {
		// call under test
		HttpResponse<String> response = send(request("/?" + form(params())).GET());

		assertEquals(Optional.of("POST"), response.headers().firstValue("Allow"));
		assertEquals(error(405, "InvalidAction", "Send STS requests as POST /, the parameters in a form body"),
				reply(response));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testFormWithEmptyValuesAndPairs() throws Exception {
		ByteArrayInputStream body = new ByteArrayInputStream("a=1&&b&c=&d=x%3Dy+z".getBytes(UTF_8));

		// call under test
		Map<String, String> params = WebIdentitySts.form(body);

		assertEquals(Map.of("a", "1", "b", "", "c", "", "d", "x=y z"), params);
	}

	@Test
	public void testEscapeWithMarkupAndControlCharacters() {
		// call under test
		String escaped = WebIdentitySts.escape("<a href=\"x\">'&'</a>\u0000\u0007\ttab\nline");

		assertEquals("&lt;a href=&quot;x&quot;&gt;&apos;&amp;&apos;&lt;/a&gt;\ttab\nline", escaped);
	}

	@Test
	public void testStsErrorKeepsStatusAndCode() {
		// call under test
		StsError error = new StsError(403, "AccessDenied", "no");

		assertEquals(403, error.status);
		assertEquals("AccessDenied", error.code);
		assertEquals("no", error.getMessage());
	}

	/** What botocore sends for a web identity profile. */
	private static Map<String, String> params(String... overrides) {
		Map<String, String> params = new LinkedHashMap<>();
		params.put("Action", "AssumeRoleWithWebIdentity");
		params.put("Version", "2011-06-15");
		params.put("RoleArn", WebIdentitySts.ROLE_ARN);
		params.put("RoleSessionName", SESSION);
		params.put("WebIdentityToken", TOKEN);
		for (int i = 0; i < overrides.length; i += 2) {
			params.put(overrides[i], overrides[i + 1]);
		}
		return params;
	}

	private static String form(Map<String, String> params) {
		return params.entrySet().stream()
				.map(e -> URLEncoder.encode(e.getKey(), UTF_8) + "=" + URLEncoder.encode(e.getValue(), UTF_8))
				.collect(Collectors.joining("&"));
	}

	private HttpResponse<String> post(Map<String, String> params) throws Exception {
		return post(form(params));
	}

	private HttpResponse<String> post(String body) throws Exception {
		return send(request("/").header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
				.POST(HttpRequest.BodyPublishers.ofString(body)));
	}

	private HttpRequest.Builder request(String pathAndQuery) {
		return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + keyServer.port() + pathAndQuery));
	}

	private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	/** An STS error reply: its HTTP status and the Type, Code and Message of its XML. */
	private record StsReply(int status, String type, String code, String message) {
	}

	private static StsReply error(int status, String code, String message) {
		return new StsReply(status, "Sender", code, message);
	}

	private static StsReply reply(HttpResponse<String> response) throws Exception {
		Element root = xml(response.body());
		assertEquals("ErrorResponse", root.getLocalName());
		assertTrue(text(root, "RequestId").matches("[0-9a-f-]{36}"), response.body());
		return new StsReply(response.statusCode(), text(root, "Type"), text(root, "Code"), text(root, "Message"));
	}

	private static Element xml(String body) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setNamespaceAware(true);
		Document document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(body.getBytes(UTF_8)));
		Element root = document.getDocumentElement();
		assertEquals(XMLNS, root.getNamespaceURI());
		return root;
	}

	private static String text(Element root, String name) {
		NodeList nodes = root.getElementsByTagNameNS(XMLNS, name);
		assertEquals(1, nodes.getLength(), name);
		return nodes.item(0).getTextContent();
	}
}
