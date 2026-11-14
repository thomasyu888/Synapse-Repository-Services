package org.sagebionetworks.identity.broker.aws;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The bucket policy of a project's bucket. Every statement is a Deny, so the policy grants nothing by itself (and is
 * never "public"): what each principal may do comes from its own IAM policy, and this policy narrows it.
 * <ul>
 * <li>Nobody but {@code synapse-user-data} sessions, the Synapse backend and the broker may touch the bucket.</li>
 * <li>{@code synapse-user-data} sessions must be tagged with this project and carry a SourceIdentity.</li>
 * <li>The backend may only check objects: {@code s3:GetObjectAttributes}, plus {@code s3:GetObject}, which S3 also
 * requires for it. The content stays unreadable to the backend: it is encrypted with the project's key, whose key
 * policy names only the project's sessions and the broker.</li>
 * <li>The broker may only set the bucket up ({@link #BROKER_ACTIONS}): no object access.</li>
 * <li>Every PutObject uses SSE-KMS; over TLS only, outside the sandbox's plain-HTTP emulator.</li>
 * <li>While the project's migration window is open (and only then), the migration principal may copy legacy files in,
 * tag them and read them back to verify them ({@link #MIGRATION_ACTIONS}), with its SourceIdentity. Closing the window
 * puts the policy back without it.</li>
 * </ul>
 * Principals are IAM ARN patterns ({@code ArnLike}), so a bucket created under one stack instance admits the roles of
 * the next.
 */
public final class BucketPolicyFactory {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** What the backend may do: check that an object exists and its size. */
	public static final List<String> BACKEND_ACTIONS = List.of("s3:GetObjectAttributes", "s3:GetObject");

	/** What the broker may do: create and set up the bucket, as {@link ProjectBucketManager} does. */
	public static final List<String> BROKER_ACTIONS = List.of("s3:CreateBucket", "s3:PutBucketPolicy",
			"s3:PutEncryptionConfiguration", "s3:PutBucketPublicAccessBlock", "s3:PutBucketOwnershipControls",
			"s3:PutBucketCORS", "s3:PutLifecycleConfiguration", "s3:PutBucketTagging", "s3:GetBucket*");

	/**
	 * What the migration principal may do while a project's window is open: copy objects in (CopyObject and multipart
	 * copy are PutObject), tag them, and read them back to verify them. No delete, no bucket settings.
	 */
	public static final List<String> MIGRATION_ACTIONS = List.of("s3:PutObject", "s3:PutObjectTagging", "s3:GetObject",
			"s3:GetObjectTagging", "s3:GetObjectAttributes", "s3:ListBucket", "s3:AbortMultipartUpload",
			"s3:ListMultipartUploadParts");

	/**
	 * The migration principal, admitted while a project's migration window is open.
	 *
	 * @param principalArnPatterns its role, as ARN patterns
	 * @param sourceIdentity       the SourceIdentity its sessions must carry, or null for none (S3 Batch Operations
	 *                             assumes the role itself and sets none)
	 */
	public record MigrationAccess(List<String> principalArnPatterns, String sourceIdentity) {
	}

	/**
	 * @param userDataRoles the {@code synapse-user-data} role, as ARN patterns
	 * @param backend       the Synapse backend's principals, as ARN patterns
	 * @param broker        the broker's own principal, as ARN patterns
	 */
	public record Principals(List<String> userDataRoles, List<String> backend, List<String> broker) {
	}

	private BucketPolicyFactory() {
	}

	public static String build(String bucket, String projectId, Principals principals, boolean requireTls) {
		return build(bucket, projectId, principals, requireTls, null);
	}

	/**
	 * @param migration the migration principal while the project's migration window is open, else null
	 */
	public static String build(String bucket, String projectId, Principals principals, boolean requireTls,
			MigrationAccess migration) {
		ObjectNode policy = MAPPER.createObjectNode();
		policy.put("Version", "2012-10-17");
		policy.put("Id", "synapse-project-" + projectId);
		ArrayNode statements = policy.putArray("Statement");
		List<String> bucketAndObjects = List.of("arn:aws:s3:::" + bucket, "arn:aws:s3:::" + bucket + "/*");

		List<String> everyoneAllowed = new ArrayList<>(principals.userDataRoles());
		everyoneAllowed.addAll(principals.backend());
		everyoneAllowed.addAll(principals.broker());
		if (migration != null) {
			everyoneAllowed.addAll(migration.principalArnPatterns());
		}
		ObjectNode only = deny(statements, "OnlyProjectSessionsTheBackendAndTheBroker", "Action", List.of("s3:*"),
				bucketAndObjects);
		strings(only.putObject("Condition").putObject("ArnNotLike").putArray("aws:PrincipalArn"), everyoneAllowed);

		ObjectNode thisProject = deny(statements, "ProjectSessionsOfThisProjectOnly", "Action", List.of("s3:*"),
				bucketAndObjects);
		ObjectNode thisProjectCondition = thisProject.putObject("Condition");
		strings(thisProjectCondition.putObject("ArnLike").putArray("aws:PrincipalArn"), principals.userDataRoles());
		thisProjectCondition.putObject("StringNotEquals").put("aws:PrincipalTag/" + ProjectKeyManager.TAG_PROJECT,
				projectId);

		ObjectNode sourceIdentity = deny(statements, "ProjectSessionsNeedASourceIdentity", "Action", List.of("s3:*"),
				bucketAndObjects);
		ObjectNode sourceIdentityCondition = sourceIdentity.putObject("Condition");
		strings(sourceIdentityCondition.putObject("ArnLike").putArray("aws:PrincipalArn"), principals.userDataRoles());
		sourceIdentityCondition.putObject("Null").put("aws:SourceIdentity", "true");

		ObjectNode backend = deny(statements, "BackendChecksObjectsOnly", "NotAction", BACKEND_ACTIONS, bucketAndObjects);
		strings(backend.putObject("Condition").putObject("ArnLike").putArray("aws:PrincipalArn"), principals.backend());

		ObjectNode broker = deny(statements, "BrokerSetsUpTheBucketOnly", "NotAction", BROKER_ACTIONS, bucketAndObjects);
		strings(broker.putObject("Condition").putObject("ArnLike").putArray("aws:PrincipalArn"), principals.broker());

		if (migration != null) {
			ObjectNode copies = deny(statements, "MigrationCopiesInOnly", "NotAction", MIGRATION_ACTIONS,
					bucketAndObjects);
			strings(copies.putObject("Condition").putObject("ArnLike").putArray("aws:PrincipalArn"),
					migration.principalArnPatterns());
			if (migration.sourceIdentity() != null) {
				ObjectNode identity = deny(statements, "MigrationNeedsItsSourceIdentity", "Action", List.of("s3:*"),
						bucketAndObjects);
				ObjectNode identityCondition = identity.putObject("Condition");
				strings(identityCondition.putObject("ArnLike").putArray("aws:PrincipalArn"),
						migration.principalArnPatterns());
				identityCondition.putObject("StringNotEquals").put("aws:SourceIdentity", migration.sourceIdentity());
			}
		}

		ObjectNode kms = deny(statements, "PutsAreEncryptedWithKms", "Action", List.of("s3:PutObject"),
				List.of("arn:aws:s3:::" + bucket + "/*"));
		kms.putObject("Condition").putObject("StringNotEquals").put("s3:x-amz-server-side-encryption", "aws:kms");

		if (requireTls) {
			ObjectNode tls = deny(statements, "RestrictToTLSRequestsOnly", "Action", List.of("s3:*"), bucketAndObjects);
			tls.putObject("Condition").putObject("Bool").put("aws:SecureTransport", "false");
		}
		return policy.toString();
	}

	private static ObjectNode deny(ArrayNode statements, String sid, String actionKey, List<String> actions,
			List<String> resources) {
		ObjectNode s = statements.addObject();
		s.put("Sid", sid);
		s.put("Effect", "Deny");
		s.put("Principal", "*");
		strings(s.putArray(actionKey), actions);
		strings(s.putArray("Resource"), resources);
		return s;
	}

	private static void strings(ArrayNode array, List<String> values) {
		values.forEach(array::add);
	}
}
