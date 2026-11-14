package org.sagebionetworks.identity.broker.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.sagebionetworks.identity.broker.aws.SessionPolicyFactoryTest.parse;
import static org.sagebionetworks.identity.broker.aws.SessionPolicyFactoryTest.statement;
import static org.sagebionetworks.identity.broker.aws.SessionPolicyFactoryTest.texts;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

public class BucketPolicyFactoryTest {

	static final String ROLE = "arn:aws:iam::123456789012:role/prod-*-synapse-user-data";
	static final String WORKERS = "arn:aws:iam::123456789012:role/prod-*-repo-workers-ecs-task-role";
	static final String REPO = "arn:aws:iam::123456789012:role/prod-*-repo-ecs-task-role";
	static final String BROKER = "arn:aws:iam::123456789012:role/prod-*-identity-broker";
	static final BucketPolicyFactory.Principals PRINCIPALS = new BucketPolicyFactory.Principals(List.of(ROLE),
			List.of(WORKERS, REPO), List.of(BROKER));
	static final List<String> BUCKET_AND_OBJECTS = List.of("arn:aws:s3:::synapse-prod-project-100",
			"arn:aws:s3:::synapse-prod-project-100/*");

	@Test
	public void testBuild() throws Exception {
		// call under test
		JsonNode p = parse(BucketPolicyFactory.build("synapse-prod-project-100", "100", PRINCIPALS, true));

		assertEquals("synapse-project-100", p.get("Id").asText());
		// Deny only: the policy grants nothing, so it is never public.
		p.get("Statement").forEach(s -> {
			assertEquals("Deny", s.get("Effect").asText());
			assertEquals("*", s.get("Principal").asText());
		});
		assertEquals(7, p.get("Statement").size());

		JsonNode only = statement(p, "OnlyProjectSessionsTheBackendAndTheBroker");
		assertEquals(List.of("s3:*"), texts(only.get("Action")));
		assertEquals(BUCKET_AND_OBJECTS, texts(only.get("Resource")));
		assertEquals(List.of(ROLE, WORKERS, REPO, BROKER), texts(only.get("Condition").get("ArnNotLike").get("aws:PrincipalArn")));

		JsonNode project = statement(p, "ProjectSessionsOfThisProjectOnly");
		assertEquals(List.of(ROLE), texts(project.get("Condition").get("ArnLike").get("aws:PrincipalArn")));
		assertEquals("100", project.get("Condition").get("StringNotEquals").get("aws:PrincipalTag/synapseProjectId").asText());

		JsonNode sourceIdentity = statement(p, "ProjectSessionsNeedASourceIdentity");
		assertEquals(List.of(ROLE), texts(sourceIdentity.get("Condition").get("ArnLike").get("aws:PrincipalArn")));
		assertEquals("true", sourceIdentity.get("Condition").get("Null").get("aws:SourceIdentity").asText());

		JsonNode backend = statement(p, "BackendChecksObjectsOnly");
		assertNull(backend.get("Action"));
		assertEquals(List.of("s3:GetObjectAttributes", "s3:GetObject"), texts(backend.get("NotAction")));
		assertEquals(BUCKET_AND_OBJECTS, texts(backend.get("Resource")));
		assertEquals(List.of(WORKERS, REPO), texts(backend.get("Condition").get("ArnLike").get("aws:PrincipalArn")));

		JsonNode broker = statement(p, "BrokerSetsUpTheBucketOnly");
		assertEquals(BucketPolicyFactory.BROKER_ACTIONS, texts(broker.get("NotAction")));
		assertEquals(List.of(BROKER), texts(broker.get("Condition").get("ArnLike").get("aws:PrincipalArn")));

		JsonNode kms = statement(p, "PutsAreEncryptedWithKms");
		assertEquals(List.of("s3:PutObject"), texts(kms.get("Action")));
		assertEquals(List.of("arn:aws:s3:::synapse-prod-project-100/*"), texts(kms.get("Resource")));
		assertEquals("aws:kms", kms.get("Condition").get("StringNotEquals").get("s3:x-amz-server-side-encryption").asText());

		assertEquals("false", statement(p, "RestrictToTLSRequestsOnly").get("Condition").get("Bool")
				.get("aws:SecureTransport").asText());
	}

	@Test
	public void testBuildWithoutTls() throws Exception {
		// call under test
		JsonNode p = parse(BucketPolicyFactory.build("sandbox-project-100", "100", PRINCIPALS, false));

		assertEquals(6, p.get("Statement").size());
		assertNull(statement(p, "RestrictToTLSRequestsOnly"));
	}

	static final String MIGRATION = "arn:aws:iam::123456789012:role/prod-*-synapse-migration";

	@Test
	public void testBuildWithoutMigrationWindow() throws Exception {
		// call under test
		JsonNode p = parse(BucketPolicyFactory.build("synapse-prod-project-100", "100", PRINCIPALS, true, null));

		assertNull(statement(p, "MigrationCopiesInOnly"));
		assertNull(statement(p, "MigrationNeedsItsSourceIdentity"));
		assertEquals(List.of(ROLE, WORKERS, REPO, BROKER), texts(statement(p, "OnlyProjectSessionsTheBackendAndTheBroker")
				.get("Condition").get("ArnNotLike").get("aws:PrincipalArn")));
	}

	@Test
	public void testBuildWithMigrationWindow() throws Exception {
		BucketPolicyFactory.MigrationAccess migration = new BucketPolicyFactory.MigrationAccess(List.of(MIGRATION),
				"synapse-migration");

		// call under test
		JsonNode p = parse(BucketPolicyFactory.build("synapse-prod-project-100", "100", PRINCIPALS, true, migration));

		assertEquals(9, p.get("Statement").size());
		p.get("Statement").forEach(s -> assertEquals("Deny", s.get("Effect").asText()));
		// The migration principal is let through the first statement...
		assertEquals(List.of(ROLE, WORKERS, REPO, BROKER, MIGRATION), texts(statement(p, "OnlyProjectSessionsTheBackendAndTheBroker")
				.get("Condition").get("ArnNotLike").get("aws:PrincipalArn")));
		// ...to copy in, tag and read back only: no delete, no bucket settings.
		JsonNode copies = statement(p, "MigrationCopiesInOnly");
		assertEquals(BucketPolicyFactory.MIGRATION_ACTIONS, texts(copies.get("NotAction")));
		assertEquals(BUCKET_AND_OBJECTS, texts(copies.get("Resource")));
		assertEquals(List.of(MIGRATION), texts(copies.get("Condition").get("ArnLike").get("aws:PrincipalArn")));
		assertEquals(false, BucketPolicyFactory.MIGRATION_ACTIONS.stream().anyMatch(a -> a.contains("Delete")));
		// ...and only with its SourceIdentity.
		JsonNode identity = statement(p, "MigrationNeedsItsSourceIdentity");
		assertEquals(List.of("s3:*"), texts(identity.get("Action")));
		assertEquals(List.of(MIGRATION), texts(identity.get("Condition").get("ArnLike").get("aws:PrincipalArn")));
		assertEquals("synapse-migration", identity.get("Condition").get("StringNotEquals").get("aws:SourceIdentity").asText());
		// Its copies are SSE-KMS like every other put.
		assertEquals("aws:kms", statement(p, "PutsAreEncryptedWithKms").get("Condition").get("StringNotEquals")
				.get("s3:x-amz-server-side-encryption").asText());
	}

	@Test
	public void testBuildWithMigrationWindowWithoutSourceIdentity() throws Exception {
		// S3 Batch Operations assumes the role itself and sets no SourceIdentity.
		BucketPolicyFactory.MigrationAccess migration = new BucketPolicyFactory.MigrationAccess(List.of(MIGRATION), null);

		// call under test
		JsonNode p = parse(BucketPolicyFactory.build("synapse-prod-project-100", "100", PRINCIPALS, true, migration));

		assertEquals(8, p.get("Statement").size());
		assertNull(statement(p, "MigrationNeedsItsSourceIdentity"));
	}
}
