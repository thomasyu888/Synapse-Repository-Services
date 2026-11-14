package org.sagebionetworks.identity.broker.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.identity.broker.TestConfigs;

import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.AssumeRoleResponse;
import software.amazon.awssdk.services.sts.model.AssumedRoleUser;
import software.amazon.awssdk.services.sts.model.Credentials;
import software.amazon.awssdk.services.sts.model.Tag;

@ExtendWith(MockitoExtension.class)
public class StsSessionIssuerTest {

	@Mock
	StsClient sts;

	/** A Keycloak user id or a Cognito sub: a 36-character UUID. */
	static final String LOGIN_SUB = "ac1e4c0d-8fd0-4de8-a7bd-2acd959e2f18";

	static SessionRequest request(String userId, String projectId, String loginSub) {
		return new SessionRequest(TestConfigs.ROLE, null, userId, projectId, loginSub, "{}", 3600);
	}

	static List<Tag> tags(String userId, String projectId, String loginSub) {
		List<Tag> tags = new ArrayList<>(List.of(Tag.builder().key("synapseUserId").value(userId).build(),
				Tag.builder().key("synapseProjectId").value(projectId).build()));
		if (loginSub != null) {
			tags.add(Tag.builder().key("synapseLoginSub").value(loginSub).build());
		}
		return tags;
	}

	@Test
	public void testAssumeRoleRequestShape() {
		AssumeRoleRequest r = StsSessionIssuer.toRequest(new SessionRequest(TestConfigs.ROLE, null, "3350001", "100",
				LOGIN_SUB, "{\"Version\":\"2012-10-17\"}", 3600));

		assertEquals(TestConfigs.ROLE, r.roleArn());
		// CloudTrail's S3 and KMS data events name the login-service user in userIdentity.arn.
		assertEquals("u3350001-p100-" + LOGIN_SUB, r.roleSessionName());
		assertEquals("synapse-3350001", r.sourceIdentity());
		// The AssumeRole event carries the loginSub in requestParameters.tags.
		assertEquals(tags("3350001", "100", LOGIN_SUB), r.tags());
		// Tags are not transitive.
		assertTrue(r.transitiveTagKeys().isEmpty());
		assertEquals("{\"Version\":\"2012-10-17\"}", r.policy());
		assertEquals(3600, r.durationSeconds());
		assertNull(r.externalId());
	}

	@Test
	public void testPartnerExternalId() {
		AssumeRoleRequest r = StsSessionIssuer.toRequest(
				new SessionRequest(TestConfigs.PARTNER_ROLE, "partner-ext", "7", "100", LOGIN_SUB, "{}", 3600));
		assertEquals("partner-ext", r.externalId());
		assertEquals(TestConfigs.PARTNER_ROLE, r.roleArn());
		assertEquals("u7-p100-" + LOGIN_SUB, r.roleSessionName());
		assertEquals(tags("7", "100", LOGIN_SUB), r.tags());
	}

	@Test
	public void testAssume() {
		Instant exp = Instant.parse("2026-11-13T13:00:00Z");
		when(sts.assumeRole(any(AssumeRoleRequest.class))).thenReturn(AssumeRoleResponse.builder()
				.credentials(Credentials.builder().accessKeyId("ASIA1").secretAccessKey("secret").sessionToken("tok")
						.expiration(exp).build())
				.assumedRoleUser(AssumedRoleUser.builder()
						.arn("arn:aws:sts::000000000000:assumed-role/synapse-user-data/u7-p100-" + LOGIN_SUB).build())
				.build());

		AssumedSession s = new StsSessionIssuer(sts).assume(request("7", "100", LOGIN_SUB));

		assertEquals("ASIA1", s.accessKeyId());
		assertEquals("secret", s.secretAccessKey());
		assertEquals("tok", s.sessionToken());
		assertEquals(exp, s.expiration());
		assertEquals("arn:aws:sts::000000000000:assumed-role/synapse-user-data/u7-p100-" + LOGIN_SUB, s.sessionArn());
		ArgumentCaptor<AssumeRoleRequest> sent = ArgumentCaptor.forClass(AssumeRoleRequest.class);
		verify(sts).assumeRole(sent.capture());
		assertEquals("synapse-7", sent.getValue().sourceIdentity());
		assertEquals("u7-p100-" + LOGIN_SUB, sent.getValue().roleSessionName());
	}

	@Test
	public void testToRequestWithSixtyFourCharacterName() {
		// u1234567-p1234567- is 18 characters: a 46-character loginSub makes exactly STS's 64.
		String loginSub = "a".repeat(46);
		SessionRequest request = request("1234567", "1234567", loginSub);

		// call under test
		AssumeRoleRequest r = StsSessionIssuer.toRequest(request);

		assertEquals("u1234567-p1234567-" + loginSub, r.roleSessionName());
		assertEquals(64, r.roleSessionName().length());
		assertEquals(tags("1234567", "1234567", loginSub), r.tags());
		assertNull(request.loginSubFallback());
	}

	@Test
	public void testToRequestWithLoginSubTooLongForTheName() {
		String loginSub = "a".repeat(47);
		SessionRequest request = request("1234567", "1234567", loginSub);

		// call under test
		AssumeRoleRequest r = StsSessionIssuer.toRequest(request);

		// The old name, and the tag still carries the loginSub.
		assertEquals("u1234567-p1234567", r.roleSessionName());
		assertEquals(tags("1234567", "1234567", loginSub), r.tags());
		assertEquals(SessionRequest.LOGIN_SUB_NOT_IN_SESSION_NAME, request.loginSubFallback());
	}

	@Test
	public void testToRequestWithLoginSubOfTagOnlyCharacters() {
		// ':' and '/' are allowed in a tag value, not in a session name.
		String loginSub = "us-east-1:pipeline/7";
		SessionRequest request = request("7", "100", loginSub);

		// call under test
		AssumeRoleRequest r = StsSessionIssuer.toRequest(request);

		assertEquals("u7-p100", r.roleSessionName());
		assertEquals(tags("7", "100", loginSub), r.tags());
		assertEquals(SessionRequest.LOGIN_SUB_NOT_IN_SESSION_NAME, request.loginSubFallback());
	}

	@Test
	public void testToRequestWithLoginSubOfNameOnlyCharacters() {
		// ',' is allowed in a session name, not in a tag value.
		String loginSub = "pipeline,7";
		SessionRequest request = request("7", "100", loginSub);

		// call under test
		AssumeRoleRequest r = StsSessionIssuer.toRequest(request);

		assertEquals("u7-p100-pipeline,7", r.roleSessionName());
		assertEquals(tags("7", "100", null), r.tags());
		assertEquals(SessionRequest.LOGIN_SUB_NOT_TAGGED, request.loginSubFallback());
	}

	@Test
	public void testToRequestWithLoginSubThatFitsNeither() {
		String loginSub = "auth0|7";
		SessionRequest request = request("7", "100", loginSub);

		// call under test
		AssumeRoleRequest r = StsSessionIssuer.toRequest(request);

		assertEquals("u7-p100", r.roleSessionName());
		assertEquals(tags("7", "100", null), r.tags());
		assertEquals(SessionRequest.LOGIN_SUB_NOT_IN_SESSION_NAME_OR_TAG, request.loginSubFallback());
	}

	@Test
	public void testToRequestWithLoginSubTooLongForATag() {
		String loginSub = "a".repeat(257);
		SessionRequest request = request("7", "100", loginSub);

		// call under test
		AssumeRoleRequest r = StsSessionIssuer.toRequest(request);

		assertEquals("u7-p100", r.roleSessionName());
		assertEquals(tags("7", "100", null), r.tags());
		assertEquals(SessionRequest.LOGIN_SUB_NOT_IN_SESSION_NAME_OR_TAG, request.loginSubFallback());
	}

	@Test
	public void testToRequestWithLoginSubOfTwoHundredFiftySixCharacters() {
		String loginSub = "a".repeat(256);
		SessionRequest request = request("7", "100", loginSub);

		// call under test
		AssumeRoleRequest r = StsSessionIssuer.toRequest(request);

		assertEquals(tags("7", "100", loginSub), r.tags());
		assertEquals(SessionRequest.LOGIN_SUB_NOT_IN_SESSION_NAME, request.loginSubFallback());
	}
}
