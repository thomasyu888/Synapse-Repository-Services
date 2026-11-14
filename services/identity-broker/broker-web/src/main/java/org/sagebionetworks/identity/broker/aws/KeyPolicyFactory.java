package org.sagebionetworks.identity.broker.aws;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The key policy of a per-project KMS key: the broker administers it, and
 * only {@code synapse-user-data} sessions tagged with this project may use
 * it, with the matching encryption context. Nobody else, the Synapse backend
 * included, is named. While the project's migration window is open, the
 * migration principal may also encrypt (copies in) and decrypt (verifying them)
 * with the project's encryption context.
 */
public final class KeyPolicyFactory {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	public static final String[] ADMIN_ACTIONS = { "kms:DescribeKey", "kms:GetKeyPolicy", "kms:PutKeyPolicy",
			"kms:TagResource", "kms:CreateAlias" };
	public static final String[] USE_ACTIONS = { "kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey" };

	private KeyPolicyFactory() {
	}

	private static String accountOf(String arn) {
		String[] parts = arn.split(":");
		if (parts.length < 6) {
			throw new IllegalArgumentException("Not an ARN: " + arn);
		}
		return parts[4];
	}

	public static String build(String projectId, String brokerPrincipalArn, String userDataRoleArn) {
		return build(projectId, brokerPrincipalArn, userDataRoleArn, null);
	}

	/**
	 * @param migration the migration principal while the project's migration window is open, else null. A key policy
	 *                  names no ARN pattern as a principal, so the statement names any principal of the account and
	 *                  narrows it with {@code ArnLike aws:PrincipalArn}.
	 */
	public static String build(String projectId, String brokerPrincipalArn, String userDataRoleArn,
			BucketPolicyFactory.MigrationAccess migration) {
		ObjectNode policy = MAPPER.createObjectNode();
		policy.put("Version", "2012-10-17");
		policy.put("Id", "synapse-project-" + projectId);
		ArrayNode statements = policy.putArray("Statement");

		ObjectNode admin = statements.addObject();
		admin.put("Sid", "BrokerAdministersKey");
		admin.put("Effect", "Allow");
		admin.putObject("Principal").put("AWS", brokerPrincipalArn);
		ArrayNode adminActions = admin.putArray("Action");
		for (String a : ADMIN_ACTIONS) {
			adminActions.add(a);
		}
		admin.put("Resource", "*");

		ObjectNode use = statements.addObject();
		use.put("Sid", "ProjectSessionsUseKey");
		use.put("Effect", "Allow");
		use.putObject("Principal").put("AWS", userDataRoleArn);
		ArrayNode useActions = use.putArray("Action");
		for (String a : USE_ACTIONS) {
			useActions.add(a);
		}
		use.put("Resource", "*");
		ObjectNode equals = use.putObject("Condition").putObject("StringEquals");
		equals.put("aws:PrincipalTag/synapseProjectId", projectId);
		equals.put("kms:EncryptionContext:synapseProjectId", projectId);

		if (migration != null) {
			ObjectNode copies = statements.addObject();
			copies.put("Sid", "MigrationEncryptsCopiesWhileItsWindowIsOpen");
			copies.put("Effect", "Allow");
			copies.putObject("Principal").put("AWS", "arn:aws:iam::" + accountOf(brokerPrincipalArn) + ":root");
			ArrayNode copyActions = copies.putArray("Action");
			for (String a : USE_ACTIONS) {
				copyActions.add(a);
			}
			copies.put("Resource", "*");
			ObjectNode condition = copies.putObject("Condition");
			ArrayNode principals = condition.putObject("ArnLike").putArray("aws:PrincipalArn");
			migration.principalArnPatterns().forEach(principals::add);
			condition.putObject("StringEquals").put("kms:EncryptionContext:synapseProjectId", projectId);
		}
		return policy.toString();
	}
}
