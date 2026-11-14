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
}
