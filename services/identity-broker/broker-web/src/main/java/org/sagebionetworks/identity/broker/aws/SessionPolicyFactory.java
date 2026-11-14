package org.sagebionetworks.identity.broker.aws;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Builds the session policy passed to AssumeRole, in the shape of
 * repository-managers' sts-policy-template.json.vtp: list under the prefix,
 * object access under the prefix, plus the project's KMS key. The session can
 * only ever be narrower than the role's own ABAC policy.
 * <p>
 * In a project's own bucket {@code readPrefix} is empty (the whole bucket) and
 * {@code writePrefix} is {@code {userId}/}; in a partner's bucket they are
 * {@code {baseKey/}{projectId}/} and {@code {baseKey/}{projectId}/{userId}/}.
 * <ul>
 * <li>read_only: List, Get and GetObjectAttributes under {@code readPrefix};
 * kms:Decrypt on the key.</li>
 * <li>read_write: adds Put and multipart under {@code writePrefix} (the
 * caller's own folder); kms:Decrypt, Encrypt and GenerateDataKey.</li>
 * </ul>
 */
public final class SessionPolicyFactory {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private SessionPolicyFactory() {
	}

	public static String build(String bucket, String readPrefix, String writePrefix, String kmsKeyArn,
			Permission permission) {
		ObjectNode policy = MAPPER.createObjectNode();
		policy.put("Version", "2012-10-17");
		ArrayNode statements = policy.putArray("Statement");

		ObjectNode list = statement(statements, "ListProjectPrefix", "s3:ListBucket");
		list.putArray("Resource").add("arn:aws:s3:::" + bucket);
		if (!readPrefix.isEmpty()) {
			// A listing without a prefix has no s3:prefix, which a condition would refuse: only a prefix narrows.
			list.putObject("Condition").putObject("StringLike").putArray("s3:prefix").add(readPrefix + "*");
		}

		ObjectNode read = statement(statements, "ReadProjectObjects", "s3:GetObject", "s3:GetObjectAttributes");
		read.putArray("Resource").add("arn:aws:s3:::" + bucket + "/" + readPrefix + "*");

		if (permission == Permission.READ_WRITE) {
			ObjectNode write = statement(statements, "WriteOwnObjects", "s3:PutObject", "s3:AbortMultipartUpload",
					"s3:ListMultipartUploadParts");
			write.putArray("Resource").add("arn:aws:s3:::" + bucket + "/" + writePrefix + "*");

			ObjectNode uploads = statement(statements, "ListOwnMultipartUploads", "s3:ListBucketMultipartUploads");
			uploads.putArray("Resource").add("arn:aws:s3:::" + bucket);
			uploads.putObject("Condition").putObject("StringLike").putArray("s3:prefix").add(writePrefix + "*");

			ObjectNode key = statement(statements, "UseProjectKey", "kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey");
			key.putArray("Resource").add(kmsKeyArn);
		} else {
			ObjectNode key = statement(statements, "UseProjectKey", "kms:Decrypt");
			key.putArray("Resource").add(kmsKeyArn);
		}
		return policy.toString();
	}

	private static ObjectNode statement(ArrayNode statements, String sid, String... actions) {
		ObjectNode s = statements.addObject();
		s.put("Sid", sid);
		s.put("Effect", "Allow");
		ArrayNode a = s.putArray("Action");
		for (String action : actions) {
			a.add(action);
		}
		return s;
	}

	/** A partner bucket's prefix for a project: {@code {baseKey/}{projectId}/} */
	public static String readPrefix(String baseKey, String projectId) {
		return basePrefix(baseKey) + projectId + "/";
	}

	static String basePrefix(String baseKey) {
		if (baseKey == null) {
			return "";
		}
		String b = baseKey.strip();
		while (b.startsWith("/")) {
			b = b.substring(1);
		}
		while (b.endsWith("/")) {
			b = b.substring(0, b.length() - 1);
		}
		return b.isEmpty() ? "" : b + "/";
	}
}
