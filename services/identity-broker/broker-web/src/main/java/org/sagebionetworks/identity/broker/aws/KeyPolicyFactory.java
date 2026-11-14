package org.sagebionetworks.identity.broker.aws;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The key policy of a per-project KMS key: the broker administers it, and
 * only {@code synapse-user-data} sessions tagged with this project may use
 * it, with the matching encryption context. Nobody else, the Synapse backend
 * included, is named.
 */
public final class KeyPolicyFactory {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	public static final String[] ADMIN_ACTIONS = { "kms:DescribeKey", "kms:GetKeyPolicy", "kms:PutKeyPolicy",
			"kms:TagResource", "kms:CreateAlias" };
	public static final String[] USE_ACTIONS = { "kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey" };

	private KeyPolicyFactory() {
	}

	public static String build(String projectId, String brokerPrincipalArn, String userDataRoleArn) {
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
		return policy.toString();
	}
}
