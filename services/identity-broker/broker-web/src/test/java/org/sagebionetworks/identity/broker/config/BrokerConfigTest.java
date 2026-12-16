package org.sagebionetworks.identity.broker.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.broker.TestConfigs;

public class BrokerConfigTest {

	@Test
	public void testDefaults() {
		BrokerConfig c = TestConfigs.config();
		assertEquals("identity-broker", c.audience());
		assertEquals(Set.of("identity-broker-web", "identity-broker-sdk", "pipeline-demo"), c.allowedClients());
		assertEquals(Set.of("pipeline-demo"), c.serviceAccountClients());
		assertEquals("http://backend:8080/services-repository-develop-SNAPSHOT/auth/v1", c.synapseAuthUrl());
		assertEquals("http://backend:8080/services-repository-develop-SNAPSHOT/file/v1", c.synapseFileUrl());
		assertEquals("arn:aws:iam::000000000000:user/identity-broker", c.brokerPrincipalArn());
		assertEquals("us-east-1", c.region());
		assertEquals(3600, c.sessionDurationSeconds());
		assertEquals(Set.of("http://127.0.0.1:8888"), c.corsOrigins());
		assertEquals("http://127.0.0.1:8180/realms/synapse-id/protocol/openid-connect/auth", c.authorizationEndpoint());
	}

	@Test
	public void testRequired() {
		Map<String, String> env = TestConfigs.env();
		env.remove("BROKER_ADMIN_PASSWORD");
		assertThrows(IllegalStateException.class, () -> BrokerConfig.fromMap(env));
	}
}
