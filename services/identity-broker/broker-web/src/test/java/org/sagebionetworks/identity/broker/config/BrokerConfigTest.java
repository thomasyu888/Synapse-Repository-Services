package org.sagebionetworks.identity.broker.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.broker.TestConfigs;

public class BrokerConfigTest {

	@Test
	public void testDefaults() {
		BrokerConfig c = TestConfigs.config();
		assertEquals("identity-broker", c.audience());
		assertEquals(Set.of("identity-broker-web", "identity-broker-sdk", "synapse-web", "pipeline-demo"), c.allowedClients());
		assertEquals("synapse-web", c.directLoginClientId());
		assertEquals(Set.of("pipeline-demo"), c.serviceAccountClients());
		assertEquals("http://backend:8080/services-repository-develop-SNAPSHOT/auth/v1", c.synapseAuthUrl());
		assertEquals("http://backend:8080/services-repository-develop-SNAPSHOT/file/v1", c.synapseFileUrl());
		assertEquals("arn:aws:iam::000000000000:user/identity-broker", c.brokerPrincipalArn());
		assertEquals("us-east-1", c.region());
		assertEquals(3600, c.sessionDurationSeconds());
		assertEquals(Set.of("http://127.0.0.1:8888"), c.corsOrigins());
		assertEquals("http://127.0.0.1:8180/realms/synapse-id/protocol/openid-connect/auth", c.authorizationEndpoint());
		// The sandbox's project buckets and the principals their policies name.
		assertEquals("sandbox-project-{projectId}", c.projectBucketTemplate());
		assertEquals(List.of(TestConfigs.ROLE), c.userDataRoleArnPatterns());
		assertEquals(List.of("arn:aws:iam::000000000000:root"), c.backendPrincipalArns());
		assertEquals(List.of("arn:aws:iam::000000000000:user/identity-broker"), c.brokerPrincipalArnPatterns());
		assertEquals("sandbox", c.stack());
		// The emulator is plain HTTP.
		assertFalse(c.s3RequireTls());
		assertEquals(Set.of("partner-bucket"), c.allowedBuckets());
		// The legacy-storage migration's principal, admitted only while a project's window is open.
		assertEquals(List.of("arn:aws:iam::000000000000:role/synapse-migration"), c.migrationPrincipalArnPatterns());
		assertEquals("synapse-migration", c.migrationSourceIdentity());
	}

	@Test
	public void testMigrationPrincipalSettings() {
		Map<String, String> env = TestConfigs.env();
		env.put("BROKER_MIGRATION_PRINCIPAL_ARN_PATTERNS", "arn:aws:iam::123456789012:role/prod-*-synapse-migration");
		env.put("BROKER_MIGRATION_SOURCE_IDENTITY", "none");
		BrokerConfig c = BrokerConfig.fromMap(env);
		assertEquals(List.of("arn:aws:iam::123456789012:role/prod-*-synapse-migration"), c.migrationPrincipalArnPatterns());
		// S3 Batch Operations sets no SourceIdentity.
		assertEquals(null, c.migrationSourceIdentity());
	}

	@Test
	public void testStackSettings() {
		Map<String, String> env = TestConfigs.env();
		env.put("BROKER_PROJECT_BUCKET_TEMPLATE", "synapse-prod-project-{projectId}");
		env.put("BROKER_USER_DATA_ROLE_ARN_PATTERNS", "arn:aws:iam::123456789012:role/prod-*-synapse-user-data");
		env.put("BROKER_BACKEND_PRINCIPAL_ARNS", "arn:aws:iam::123456789012:role/prod-*-repo-workers-ecs-task-role,"
				+ " arn:aws:iam::123456789012:role/prod-*-repo-ecs-task-role");
		env.put("BROKER_STACK", "prod");
		env.put("BROKER_S3_PUBLIC_ENDPOINT", "https://s3.us-east-1.amazonaws.com");
		BrokerConfig c = BrokerConfig.fromMap(env);
		assertEquals("synapse-prod-project-{projectId}", c.projectBucketTemplate());
		assertEquals(List.of("arn:aws:iam::123456789012:role/prod-*-repo-workers-ecs-task-role",
				"arn:aws:iam::123456789012:role/prod-*-repo-ecs-task-role"), c.backendPrincipalArns());
		assertEquals("prod", c.stack());
		assertTrue(c.s3RequireTls());
	}

	@Test
	public void testInvalidProjectBucketTemplates() {
		for (String template : List.of("sandbox-project", "p-{projectId}-{projectId}", "Sandbox-{projectId}",
				"sandbox_project_{projectId}", "{projectId}.", "xn--{projectId}",
				"a-very-long-project-bucket-name-prefix-for-synapse-{projectId}")) {
			Map<String, String> env = TestConfigs.env();
			env.put("BROKER_PROJECT_BUCKET_TEMPLATE", template);
			assertThrows(IllegalArgumentException.class, () -> BrokerConfig.fromMap(env), template);
		}
	}

	@Test
	public void testRequired() {
		Map<String, String> env = TestConfigs.env();
		env.remove("BROKER_ADMIN_PASSWORD");
		assertThrows(IllegalStateException.class, () -> BrokerConfig.fromMap(env));
	}
}
