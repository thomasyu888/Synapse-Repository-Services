package org.sagebionetworks.s3gateway.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.s3gateway.launcher.GatewayStsClient.S3Key;
import org.sagebionetworks.s3gateway.launcher.GatewayStsClient.StsException;
import org.sagebionetworks.s3gateway.launcher.StubServer.Recorded;

public class GatewayStsClientTest {

	private static final String XML = "text/xml";
	private static final String SUCCESS = """
			<AssumeRoleWithWebIdentityResponse xmlns="https://sts.amazonaws.com/doc/2011-06-15/">
			  <AssumeRoleWithWebIdentityResult>
			    <Credentials>
			      <AccessKeyId>SYN2sealed</AccessKeyId>
			      <SecretAccessKey>the-secret</SecretAccessKey>
			      <SessionToken></SessionToken>
			      <Expiration>2026-12-13T10:00:00Z</Expiration>
			    </Credentials>
			  </AssumeRoleWithWebIdentityResult>
			</AssumeRoleWithWebIdentityResponse>""";

	private StubServer gateway;
	private GatewayStsClient sts;

	@BeforeEach
	public void before() throws Exception {
		gateway = new StubServer();
		sts = new GatewayStsClient(gateway.uri("/"), HttpClient.newHttpClient());
	}

	@AfterEach
	public void after() {
		gateway.close();
	}

	@Test
	public void testAssumeRole() {
		gateway.answer(200, XML, SUCCESS);

		// call under test
		S3Key key = sts.assumeRole("the.token", "3350396", Duration.ofHours(1));

		assertEquals(new S3Key("SYN2sealed", "the-secret", Instant.parse("2026-12-13T10:00:00Z")), key);
		assertEquals(List.of(new Recorded("POST", "/", null, null, "application/x-www-form-urlencoded",
				"Action=AssumeRoleWithWebIdentity&Version=2011-06-15"
						+ "&RoleArn=arn%3Aaws%3Aiam%3A%3A000000000000%3Arole%2Fsynapse-gateway"
						+ "&RoleSessionName=3350396&WebIdentityToken=the.token&DurationSeconds=3600")),
				gateway.requests());
	}

	@Test
	public void testAssumeRoleWithRefusals() {
		for (String code : List.of("AccessDenied", "InvalidIdentityToken", "ValidationError", "MissingAction",
				"InvalidAction")) {
			gateway.answer(code.equals("AccessDenied") ? 403 : 400, XML, error(code, "Refused for a reason"));

			StsException e = assertThrows(StsException.class, () -> {
				// call under test
				sts.assumeRole("the.token", "3350396", Duration.ofHours(1));
			});

			assertTrue(e.isRefusal(), code);
			assertEquals(code, e.code());
			assertEquals(code + ": Refused for a reason", e.getMessage());
		}
	}

	@Test
	public void testAssumeRoleWithPassingErrors() {
		gateway.answer(400, XML, error("IDPCommunicationError", "Synapse could not be reached"));
		gateway.answer(500, XML, error("InternalFailure", "The gateway failed"));
		for (int status : new int[] { 400, 500 }) {

			StsException e = assertThrows(StsException.class, () -> {
				// call under test
				sts.assumeRole("the.token", "3350396", Duration.ofHours(1));
			});

			assertFalse(e.isRefusal(), e.getMessage());
			assertEquals(status, e.status());
		}
	}

	@Test
	public void testAssumeRoleWithErrorThatIsNotXml() {
		gateway.answer(502, "text/html", "<html>Bad gateway");

		StsException e = assertThrows(StsException.class, () -> {
			// call under test
			sts.assumeRole("the.token", "3350396", Duration.ofHours(1));
		});

		assertEquals("HTTP 502", e.code());
		assertFalse(e.isRefusal());
	}

	@Test
	public void testAssumeRoleWithAnswerLackingCredentials() {
		gateway.answer(200, XML, "<AssumeRoleWithWebIdentityResponse/>");
		gateway.answer(200, XML, SUCCESS.replace("2026-12-13T10:00:00Z", "an hour from now"));
		gateway.answer(200, "text/plain", "");
		for (String expected : List.of("The gateway's answer has no credentials",
				"The gateway's answer has no valid Expiration", "The gateway's answer is not XML")) {

			StsException e = assertThrows(StsException.class, () -> {
				// call under test
				sts.assumeRole("the.token", "3350396", Duration.ofHours(1));
			});

			assertEquals("MalformedAnswer: " + expected, e.getMessage());
		}
	}

	@Test
	public void testAssumeRoleWithDoctype() {
		// an answer with a DTD could pull in external entities; it is not read
		gateway.answer(200, XML, "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
				+ SUCCESS.replace("SYN2sealed", "&x;"));

		StsException e = assertThrows(StsException.class, () -> {
			// call under test
			sts.assumeRole("the.token", "3350396", Duration.ofHours(1));
		});

		assertEquals("MalformedAnswer: The gateway's answer is not XML", e.getMessage());
	}

	@Test
	public void testAssumeRoleWithGatewayUnreachable() {
		gateway.close();

		UncheckedIOException e = assertThrows(UncheckedIOException.class, () -> {
			// call under test
			sts.assumeRole("the.token", "3350396", Duration.ofHours(1));
		});

		assertEquals("The S3 gateway's STS could not be reached", e.getMessage());
	}

	@Test
	public void testS3KeyToStringLeavesKeyOut() {
		// call under test
		String text = new S3Key("SYN2sealed", "the-secret", Instant.parse("2026-12-13T10:00:00Z")).toString();

		assertEquals("S3Key[expiration=2026-12-13T10:00:00Z]", text);
	}

	private static String error(String code, String message) {
		return "<ErrorResponse xmlns=\"https://sts.amazonaws.com/doc/2011-06-15/\"><Error><Type>Sender</Type><Code>"
				+ code + "</Code><Message>" + message + "</Message></Error><RequestId>r1</RequestId></ErrorResponse>";
	}
}
