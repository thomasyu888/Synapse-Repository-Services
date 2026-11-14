package org.sagebionetworks.identity.broker.aws;

import java.util.ArrayList;
import java.util.List;

import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.AssumeRoleResponse;
import software.amazon.awssdk.services.sts.model.Tag;

/**
 * Creates a user's session: AssumeRole with SourceIdentity
 * {@code synapse-{userId}}, session tags {@code synapseUserId},
 * {@code synapseProjectId} and {@code synapseLoginSub} (not transitive),
 * session name {@code u{userId}-p{projectId}-{loginSub}} and the session
 * policy. The name and the loginSub tag fall back as
 * {@link SessionRequest#roleSessionName()} and
 * {@link SessionRequest#loginSubTagged()} say. Only the broker's own
 * credentials can make this call.
 */
public class StsSessionIssuer {

	public static final String TAG_USER = "synapseUserId";
	public static final String TAG_PROJECT = "synapseProjectId";
	/** The login service's user id: CloudTrail's AssumeRole event carries it in {@code requestParameters.tags}. */
	public static final String TAG_LOGIN_SUB = "synapseLoginSub";

	private final StsClient sts;

	public StsSessionIssuer(StsClient sts) {
		this.sts = sts;
	}

	public static AssumeRoleRequest toRequest(SessionRequest r) {
		List<Tag> tags = new ArrayList<>(List.of(Tag.builder().key(TAG_USER).value(r.userId()).build(),
				Tag.builder().key(TAG_PROJECT).value(r.projectId()).build()));
		if (r.loginSubTagged()) {
			tags.add(Tag.builder().key(TAG_LOGIN_SUB).value(r.loginSub()).build());
		}
		AssumeRoleRequest.Builder b = AssumeRoleRequest.builder()
				.roleArn(r.roleArn())
				.roleSessionName(r.roleSessionName())
				.sourceIdentity(r.sourceIdentity())
				.tags(tags)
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
