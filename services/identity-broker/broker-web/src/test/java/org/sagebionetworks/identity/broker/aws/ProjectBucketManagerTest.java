package org.sagebionetworks.identity.broker.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.identity.broker.TestConfigs;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager.ProjectBucket;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager.ProjectBucketException;
import org.sagebionetworks.identity.broker.config.BrokerConfig;

import com.fasterxml.jackson.databind.JsonNode;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CORSRule;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetBucketLocationRequest;
import software.amazon.awssdk.services.s3.model.GetBucketLocationResponse;
import software.amazon.awssdk.services.s3.model.LifecycleRule;
import software.amazon.awssdk.services.s3.model.ObjectOwnership;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.PutBucketEncryptionRequest;
import software.amazon.awssdk.services.s3.model.PutBucketLifecycleConfigurationRequest;
import software.amazon.awssdk.services.s3.model.PutBucketOwnershipControlsRequest;
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest;
import software.amazon.awssdk.services.s3.model.PutBucketTaggingRequest;
import software.amazon.awssdk.services.s3.model.PutPublicAccessBlockRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.ServerSideEncryptionByDefault;
import software.amazon.awssdk.services.s3.model.ServerSideEncryptionRule;
import software.amazon.awssdk.services.s3.model.Tag;

@ExtendWith(MockitoExtension.class)
public class ProjectBucketManagerTest {

	static final String BUCKET = "sandbox-project-100";
	static final String KEY = "arn:aws:kms:us-east-1:000000000000:key/k-100";

	@Mock
	S3Client s3;

	ProjectBucketManager manager;

	@BeforeEach
	public void before() {
		manager = new ProjectBucketManager(s3, TestConfigs.config());
	}

	static S3Exception s3Error(int status) {
		return (S3Exception) S3Exception.builder().statusCode(status).message("HTTP " + status).build();
	}

	void bucketMissing() {
		when(s3.getBucketLocation(any(GetBucketLocationRequest.class))).thenThrow(s3Error(404));
	}

	void bucketExists() {
		when(s3.getBucketLocation(any(GetBucketLocationRequest.class))).thenReturn(GetBucketLocationResponse.builder().build());
	}

	/** Every setting, once, with the project's values. */
	void verifySettings() throws Exception {
		ArgumentCaptor<PutBucketOwnershipControlsRequest> ownership = ArgumentCaptor.forClass(PutBucketOwnershipControlsRequest.class);
		verify(s3).putBucketOwnershipControls(ownership.capture());
		assertEquals(ObjectOwnership.BUCKET_OWNER_ENFORCED, ownership.getValue().ownershipControls().rules().get(0).objectOwnership());

		ArgumentCaptor<PutPublicAccessBlockRequest> block = ArgumentCaptor.forClass(PutPublicAccessBlockRequest.class);
		verify(s3).putPublicAccessBlock(block.capture());
		assertTrue(block.getValue().publicAccessBlockConfiguration().blockPublicAcls());
		assertTrue(block.getValue().publicAccessBlockConfiguration().blockPublicPolicy());
		assertTrue(block.getValue().publicAccessBlockConfiguration().ignorePublicAcls());
		assertTrue(block.getValue().publicAccessBlockConfiguration().restrictPublicBuckets());

		ArgumentCaptor<PutBucketEncryptionRequest> encryption = ArgumentCaptor.forClass(PutBucketEncryptionRequest.class);
		verify(s3).putBucketEncryption(encryption.capture());
		ServerSideEncryptionRule rule = encryption.getValue().serverSideEncryptionConfiguration().rules().get(0);
		assertEquals(ServerSideEncryptionByDefault.builder().sseAlgorithm("aws:kms").kmsMasterKeyID(KEY).build(),
				rule.applyServerSideEncryptionByDefault());
		// No bucket key: KMS sees each object's own context, synapseProjectId.
		assertFalse(rule.bucketKeyEnabled());

		ArgumentCaptor<PutBucketCorsRequest> cors = ArgumentCaptor.forClass(PutBucketCorsRequest.class);
		verify(s3).putBucketCors(cors.capture());
		CORSRule corsRule = cors.getValue().corsConfiguration().corsRules().get(0);
		assertEquals(List.of("http://127.0.0.1:8888"), corsRule.allowedOrigins());
		assertEquals(List.of("GET", "PUT", "POST", "HEAD"), corsRule.allowedMethods());
		assertEquals(List.of("ETag"), corsRule.exposeHeaders());

		ArgumentCaptor<PutBucketLifecycleConfigurationRequest> lifecycle = ArgumentCaptor.forClass(PutBucketLifecycleConfigurationRequest.class);
		verify(s3).putBucketLifecycleConfiguration(lifecycle.capture());
		LifecycleRule abort = lifecycle.getValue().lifecycleConfiguration().rules().get(0);
		assertEquals("AbortIncompleteMultipartUploads", abort.id());
		assertEquals(7, abort.abortIncompleteMultipartUpload().daysAfterInitiation());

		ArgumentCaptor<PutBucketTaggingRequest> tags = ArgumentCaptor.forClass(PutBucketTaggingRequest.class);
		verify(s3).putBucketTagging(tags.capture());
		assertEquals(List.of(Tag.builder().key("synapseProjectId").value("100").build(),
				Tag.builder().key("synapseStack").value("sandbox").build()), tags.getValue().tagging().tagSet());

		ArgumentCaptor<PutBucketPolicyRequest> policy = ArgumentCaptor.forClass(PutBucketPolicyRequest.class);
		verify(s3).putBucketPolicy(policy.capture());
		assertEquals(BUCKET, policy.getValue().bucket());
		JsonNode p = SessionPolicyFactoryTest.parse(policy.getValue().policy());
		assertEquals("100", SessionPolicyFactoryTest.statement(p, "ProjectSessionsOfThisProjectOnly").get("Condition")
				.get("StringNotEquals").get("aws:PrincipalTag/synapseProjectId").asText());
		assertEquals(List.of("arn:aws:iam::000000000000:root"), SessionPolicyFactoryTest.texts(SessionPolicyFactoryTest
				.statement(p, "BackendChecksObjectsOnly").get("Condition").get("ArnLike").get("aws:PrincipalArn")));
		// The sandbox's emulator is plain HTTP: no TLS rule.
		assertEquals(null, SessionPolicyFactoryTest.statement(p, "RestrictToTLSRequestsOnly"));
	}

	@Test
	public void testBucketName() {
		assertEquals(BUCKET, manager.bucketName("100"));
	}

	@Test
	public void testCreatesMissingBucket() throws Exception {
		bucketMissing();

		// call under test
		assertEquals(new ProjectBucket(BUCKET, true), manager.ensureProjectBucket("100", KEY));

		ArgumentCaptor<CreateBucketRequest> create = ArgumentCaptor.forClass(CreateBucketRequest.class);
		verify(s3).createBucket(create.capture());
		assertEquals(BUCKET, create.getValue().bucket());
		assertEquals(ObjectOwnership.BUCKET_OWNER_ENFORCED, create.getValue().objectOwnership());
		// us-east-1 takes no location constraint.
		assertEquals(null, create.getValue().createBucketConfiguration());
		verifySettings();

		// Once per process: the second request makes no S3 call.
		assertEquals(new ProjectBucket(BUCKET, false), manager.ensureProjectBucket("100", KEY));
		verify(s3, times(1)).getBucketLocation(any(GetBucketLocationRequest.class));
	}

	@Test
	public void testExistingBucketIsSetUpAgain() throws Exception {
		bucketExists();

		// call under test
		assertEquals(new ProjectBucket(BUCKET, false), manager.ensureProjectBucket("100", KEY));

		verify(s3, never()).createBucket(any(CreateBucketRequest.class));
		verifySettings();
	}

	@Test
	public void testRaceWithAnotherRequest() throws Exception {
		bucketMissing();
		when(s3.createBucket(any(CreateBucketRequest.class)))
				.thenThrow((BucketAlreadyOwnedByYouException) BucketAlreadyOwnedByYouException.builder().statusCode(409).build());

		// call under test
		assertEquals(new ProjectBucket(BUCKET, false), manager.ensureProjectBucket("100", KEY));

		verifySettings();
	}

	@Test
	public void testNameOfAnotherAccount() {
		bucketMissing();
		when(s3.createBucket(any(CreateBucketRequest.class)))
				.thenThrow((BucketAlreadyExistsException) BucketAlreadyExistsException.builder().statusCode(409)
						.message("The requested bucket name is not available").build());

		// call under test
		ProjectBucketException e = assertThrows(ProjectBucketException.class, () -> manager.ensureProjectBucket("100", KEY));

		assertEquals("CreateBucket", e.getOperation());
		assertEquals(BUCKET, e.getBucket());
		assertTrue(e.getMessage().startsWith("CreateBucket on sandbox-project-100 failed: "), e.getMessage());
		verify(s3, never()).putBucketPolicy(any(PutBucketPolicyRequest.class));
	}

	@Test
	public void testBucketOfAnotherAccount() {
		when(s3.getBucketLocation(any(GetBucketLocationRequest.class))).thenThrow(s3Error(403));

		// call under test
		ProjectBucketException e = assertThrows(ProjectBucketException.class, () -> manager.ensureProjectBucket("100", KEY));

		assertEquals("GetBucketLocation", e.getOperation());
		verify(s3, never()).createBucket(any(CreateBucketRequest.class));
	}

	@Test
	public void testFailedSettingNamesTheCallAndIsRetried() {
		bucketExists();
		when(s3.putBucketPolicy(any(PutBucketPolicyRequest.class))).thenThrow(s3Error(403));

		// call under test
		ProjectBucketException e = assertThrows(ProjectBucketException.class, () -> manager.ensureProjectBucket("100", KEY));
		assertEquals("PutBucketPolicy", e.getOperation());

		// Not remembered as ready: the next request sets the bucket up again.
		assertThrows(ProjectBucketException.class, () -> manager.ensureProjectBucket("100", KEY));
		verify(s3, times(2)).putBucketPolicy(any(PutBucketPolicyRequest.class));
	}

	@Test
	public void testOtherRegionAndStack() {
		Map<String, String> env = TestConfigs.env();
		env.put("AWS_REGION", "us-west-2");
		env.put("BROKER_PROJECT_BUCKET_TEMPLATE", "synapse-prod-project-{projectId}");
		env.put("BROKER_STACK", "prod");
		env.put("BROKER_S3_PUBLIC_ENDPOINT", "https://s3.us-west-2.amazonaws.com");
		manager = new ProjectBucketManager(s3, BrokerConfig.fromMap(env));
		bucketMissing();

		// call under test
		assertEquals(new ProjectBucket("synapse-prod-project-100", true), manager.ensureProjectBucket("100", KEY));

		ArgumentCaptor<CreateBucketRequest> create = ArgumentCaptor.forClass(CreateBucketRequest.class);
		verify(s3).createBucket(create.capture());
		assertEquals("us-west-2", create.getValue().createBucketConfiguration().locationConstraintAsString());
		ArgumentCaptor<PutBucketPolicyRequest> policy = ArgumentCaptor.forClass(PutBucketPolicyRequest.class);
		verify(s3).putBucketPolicy(policy.capture());
		assertTrue(policy.getValue().policy().contains("RestrictToTLSRequestsOnly"));
	}

	@Test
	public void testApplyPolicyWhileMigrationWindowOpen() throws Exception {
		manager = new ProjectBucketManager(s3, TestConfigs.config(), "100"::equals);

		// call under test
		String written = manager.applyPolicy("100");

		ArgumentCaptor<PutBucketPolicyRequest> policy = ArgumentCaptor.forClass(PutBucketPolicyRequest.class);
		verify(s3).putBucketPolicy(policy.capture());
		assertEquals(BUCKET, policy.getValue().bucket());
		assertEquals(written, policy.getValue().policy());
		JsonNode p = SessionPolicyFactoryTest.parse(written);
		// The broker's default: the role synapse-migration of the user-data role's account, with its SourceIdentity.
		assertEquals(List.of("arn:aws:iam::000000000000:role/synapse-migration"), SessionPolicyFactoryTest.texts(
				SessionPolicyFactoryTest.statement(p, "MigrationCopiesInOnly").get("Condition").get("ArnLike")
						.get("aws:PrincipalArn")));
		assertEquals("synapse-migration", SessionPolicyFactoryTest.statement(p, "MigrationNeedsItsSourceIdentity")
				.get("Condition").get("StringNotEquals").get("aws:SourceIdentity").asText());
		verifyNoMoreInteractions(s3);
	}

	@Test
	public void testApplyPolicyAfterMigrationWindowClosed() throws Exception {
		manager = new ProjectBucketManager(s3, TestConfigs.config(), MigrationWindows.NONE);

		// call under test
		String written = manager.applyPolicy("100");

		assertFalse(written.contains("synapse-migration"));
		assertEquals(null, SessionPolicyFactoryTest.statement(SessionPolicyFactoryTest.parse(written), "MigrationCopiesInOnly"));
	}

	@Test
	public void testSetUpWhileMigrationWindowOpenKeepsIt() throws Exception {
		// The first credentials after a broker restart set the bucket up again: an open window stays open.
		manager = new ProjectBucketManager(s3, TestConfigs.config(), "100"::equals);
		bucketExists();

		manager.ensureProjectBucket("100", KEY);

		ArgumentCaptor<PutBucketPolicyRequest> policy = ArgumentCaptor.forClass(PutBucketPolicyRequest.class);
		verify(s3).putBucketPolicy(policy.capture());
		assertTrue(policy.getValue().policy().contains("MigrationCopiesInOnly"));
	}

	@Test
	public void testValidateTemplate() {
		ProjectBucketManager.validateTemplate("sandbox-project-{projectId}");
		ProjectBucketManager.validateTemplate("synapse-prod-project-{projectId}");
		assertThrows(IllegalArgumentException.class, () -> ProjectBucketManager.validateTemplate("sandbox-project"));
		assertThrows(IllegalArgumentException.class, () -> ProjectBucketManager.validateTemplate("192.168.1.{projectId}"));
		assertThrows(IllegalArgumentException.class, () -> ProjectBucketManager.validateTemplate("p..{projectId}"));
		assertThrows(IllegalArgumentException.class, () -> ProjectBucketManager.validateTemplate("p-{projectId}-s3alias"));
		verifyNoMoreInteractions(s3);
	}
}
