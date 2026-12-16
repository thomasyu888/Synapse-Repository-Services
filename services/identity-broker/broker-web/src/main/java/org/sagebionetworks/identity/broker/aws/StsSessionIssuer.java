package org.sagebionetworks.identity.broker.aws;

import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.AssumeRoleResponse;
import software.amazon.awssdk.services.sts.model.Tag;

/**
 * Creates a user's session: AssumeRole with SourceIdentity
 * {@code synapse-{userId}}, session tags {@code synapseUserId} and
 * {@code synapseProjectId} (not transitive), session name
 * {@code u{userId}-p{projectId}} and the session policy. Only the broker's
 * own credentials can make this call.
 */
public class StsSessionIssuer {

	public static final String TAG_USER = "synapseUserId";
	public static final String TAG_PROJECT = "synapseProjectId";

	private final StsClient sts;

	public StsSessionIssuer(StsClient sts) {
		this.sts = sts;
	}

	public static AssumeRoleRequest toRequest(SessionRequest r) {
		AssumeRoleRequest.Builder b = AssumeRoleRequest.builder()
				.roleArn(r.roleArn())
				.roleSessionName(r.roleSessionName())
				.sourceIdentity(r.sourceIdentity())
				.tags(Tag.builder().key(TAG_USER).value(r.userId()).build(),
						Tag.builder().key(TAG_PROJECT).value(r.projectId()).build())
				.policy(r.sessionPolicy())
				.durationSeconds(r.durationSeconds());
		if (r.externalId() != null) {
			b.externalId(r.externalId());
		}
		return b.build();
	}

	public AssumedSession assume(SessionRequest r) {
		AssumeRoleResponse resp = sts.assumeRole(toRequest(r));
		return new AssumedSession(resp.credentials().accessKeyId(), resp.credentials().secretAccessKey(),
				resp.credentials().sessionToken(), resp.credentials().expiration(), resp.assumedRoleUser().arn());
	}
}
