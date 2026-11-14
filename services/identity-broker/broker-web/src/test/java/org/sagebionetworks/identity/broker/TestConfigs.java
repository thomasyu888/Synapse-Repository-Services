package org.sagebionetworks.identity.broker;

import java.util.HashMap;
import java.util.Map;

import org.sagebionetworks.identity.broker.config.BrokerConfig;

public final class TestConfigs {

	public static final String ROLE = "arn:aws:iam::000000000000:role/synapse-user-data";
	public static final String PARTNER_ROLE = "arn:aws:iam::222222222222:role/partner-data";

	private TestConfigs() {
	}

	public static Map<String, String> env() {
		Map<String, String> env = new HashMap<>();
		env.put("BROKER_ISSUER", "http://127.0.0.1:8180/realms/synapse-id");
		env.put("BROKER_JWKS_URL", "http://keycloak:8080/realms/synapse-id/protocol/openid-connect/certs");
		env.put("BROKER_SYNAPSE_REPO_URL", "http://backend:8080/services-repository-develop-SNAPSHOT/repo/v1");
		env.put("BROKER_AWS_ENDPOINT", "http://localstack:4566");
		env.put("BROKER_S3_PUBLIC_ENDPOINT", "http://localhost.localstack.cloud:4566");
		env.put("BROKER_USER_DATA_ROLE_ARN", ROLE);
		// Partner buckets only: each project's own bucket comes from the template (default sandbox-project-{projectId}).
		env.put("BROKER_ALLOWED_BUCKETS", "partner-bucket");
		env.put("BROKER_ALLOWED_ROLE_ARNS", PARTNER_ROLE);
		env.put("BROKER_DB_URL", "jdbc:mysql://identity-mysql:3306/identitybroker");
		env.put("BROKER_DB_PASSWORD", "identitybroker-pass");
		env.put("BROKER_ADMIN_PASSWORD", "broker-admin");
		return env;
	}

	public static BrokerConfig config() {
		return BrokerConfig.fromMap(env());
	}
}
