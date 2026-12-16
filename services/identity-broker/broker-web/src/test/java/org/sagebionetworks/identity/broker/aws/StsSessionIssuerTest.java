package org.sagebionetworks.identity.broker.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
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

	@Test
	public void testAssumeRoleRequestShape() {
		AssumeRoleRequest r = StsSessionIssuer.toRequest(
				new SessionRequest(TestConfigs.ROLE, null, "3350001", "100", "{\"Version\":\"2012-10-17\"}", 3600));

		assertEquals(TestConfigs.ROLE, r.roleArn());
		assertEquals("u3350001-p100", r.roleSessionName());
		assertEquals("synapse-3350001", r.sourceIdentity());
		assertEquals(List.of(Tag.builder().key("synapseUserId").value("3350001").build(),
				Tag.builder().key("synapseProjectId").value("100").build()), r.tags());
		// Tags are not transitive.
		assertTrue(r.transitiveTagKeys().isEmpty());
		assertEquals("{\"Version\":\"2012-10-17\"}", r.policy());
		assertEquals(3600, r.durationSeconds());
		assertNull(r.externalId());
	}

	@Test
	public void testPartnerExternalId() {
		AssumeRoleRequest r = StsSessionIssuer.toRequest(
				new SessionRequest(TestConfigs.PARTNER_ROLE, "partner-ext", "7", "100", "{}", 3600));
		assertEquals("partner-ext", r.externalId());
		assertEquals(TestConfigs.PARTNER_ROLE, r.roleArn());
	}

	@Test
	public void testAssume() {
		Instant exp = Instant.parse("2026-11-13T13:00:00Z");
		when(sts.assumeRole(any(AssumeRoleRequest.class))).thenReturn(AssumeRoleResponse.builder()
				.credentials(Credentials.builder().accessKeyId("ASIA1").secretAccessKey("secret").sessionToken("tok")
						.expiration(exp).build())
				.assumedRoleUser(AssumedRoleUser.builder()
						.arn("arn:aws:sts::000000000000:assumed-role/synapse-user-data/u7-p100").build())
				.build());

		AssumedSession s = new StsSessionIssuer(sts)
				.assume(new SessionRequest(TestConfigs.ROLE, null, "7", "100", "{}", 3600));

		assertEquals("ASIA1", s.accessKeyId());
		assertEquals("secret", s.secretAccessKey());
		assertEquals("tok", s.sessionToken());
		assertEquals(exp, s.expiration());
		assertEquals("arn:aws:sts::000000000000:assumed-role/synapse-user-data/u7-p100", s.sessionArn());
		ArgumentCaptor<AssumeRoleRequest> sent = ArgumentCaptor.forClass(AssumeRoleRequest.class);
		verify(sts).assumeRole(sent.capture());
		assertEquals("synapse-7", sent.getValue().sourceIdentity());
	}
}
