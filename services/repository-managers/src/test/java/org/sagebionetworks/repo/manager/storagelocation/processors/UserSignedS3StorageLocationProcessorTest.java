package org.sagebionetworks.repo.manager.storagelocation.processors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.StackConfiguration;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.file.UploadType;
import org.sagebionetworks.repo.model.project.ExternalS3StorageLocationSetting;
import org.sagebionetworks.repo.model.project.UserSignedS3StorageLocationSetting;

@ExtendWith(MockitoExtension.class)
public class UserSignedS3StorageLocationProcessorTest {

	private static final String BROKER_URL = "http://127.0.0.1:8190/identity-broker/v1";
	private static final String PATTERN = "sandbox-project-{projectId}";

	@InjectMocks
	private UserSignedS3StorageLocationProcessor processor;

	@Mock
	private StackConfiguration mockStackConfig;

	@Mock
	private UserInfo mockUserInfo;

	@Mock
	private UserSignedS3StorageLocationSetting mockStorageLocation;

	/** One bucket per project, the broker's own. */
	private UserSignedS3StorageLocationSetting storageLocation;

	/** One bucket for every project, a partner's. */
	private UserSignedS3StorageLocationSetting partnerStorageLocation;

	@BeforeEach
	public void before() {
		storageLocation = new UserSignedS3StorageLocationSetting().setBucketNamePattern(PATTERN).setBrokerUrl(BROKER_URL);
		partnerStorageLocation = new UserSignedS3StorageLocationSetting().setBucket("partner-data").setBrokerUrl(BROKER_URL);
	}

	private String refused(UserSignedS3StorageLocationSetting setting) {
		return assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, setting);
		}).getMessage();
	}

	@Test
	public void testSupports() {
		assertTrue(processor.supports(UserSignedS3StorageLocationSetting.class));
	}

	@Test
	public void testSupportsWithOtherType() {
		assertFalse(processor.supports(ExternalS3StorageLocationSetting.class));
	}

	@Test
	public void testBeforeCreateWithBucketNamePattern() {
		storageLocation.setEndpointUrl("http://localhost.localstack.cloud:4566/");

		// call under test
		processor.beforeCreate(mockUserInfo, storageLocation);

		UserSignedS3StorageLocationSetting expected = new UserSignedS3StorageLocationSetting()
				.setBucketNamePattern(PATTERN)
				.setBrokerUrl(BROKER_URL)
				.setEndpointUrl("http://localhost.localstack.cloud:4566")
				.setUploadType(UploadType.S3);
		assertEquals(expected, storageLocation);
		// Synapse's own bucket does not matter to a project's own buckets
		verifyNoInteractions(mockStackConfig);
	}

	@Test
	public void testBeforeCreateWithBucketNamePatternAndEmptyBaseKey() {
		// BaseKeyStorageLocationProcessor turns a blank base key into none
		storageLocation.setBaseKey(" / ");

		// call under test
		processor.beforeCreate(mockUserInfo, storageLocation);

		assertEquals(UploadType.S3, storageLocation.getUploadType());
	}

	@Test
	public void testBeforeCreateWithInvalidBucketNamePatterns() {
		for (String pattern : List.of("sandbox-project", "p-{projectId}-{projectId}", "Sandbox-{projectId}",
				"sandbox_project_{projectId}", "{projectId}.", "192.168.0.{projectId}", "p..{projectId}", "xn--{projectId}",
				"a-very-long-project-bucket-name-prefix-for-synapse-{projectId}")) {
			storageLocation.setBucketNamePattern(pattern);

			assertEquals("The bucketNamePattern must hold {projectId} exactly once and make a valid S3 bucket name for any project id.",
					refused(storageLocation), pattern);
		}
		assertNull(storageLocation.getUploadType());
	}

	@Test
	public void testBeforeCreateWithBucketNamePatternAndBaseKey() {
		storageLocation.setBaseKey("user-signed");

		assertEquals("A bucketNamePattern takes no baseKey: each project's objects are under {userId}/ in its own bucket.",
				refused(storageLocation));
	}

	@Test
	public void testBeforeCreateWithBucketNamePatternAndPartnerFields() {
		for (UserSignedS3StorageLocationSetting setting : List.of(
				new UserSignedS3StorageLocationSetting().setBucketNamePattern(PATTERN).setBrokerUrl(BROKER_URL)
						.setRoleArn("arn:aws:iam::123456789012:role/partner-data"),
				new UserSignedS3StorageLocationSetting().setBucketNamePattern(PATTERN).setBrokerUrl(BROKER_URL)
						.setExternalId("partner-external-id"),
				new UserSignedS3StorageLocationSetting().setBucketNamePattern(PATTERN).setBrokerUrl(BROKER_URL)
						.setKmsKeyArn("arn:aws:kms:us-east-1:123456789012:key/1234abcd-12ab-34cd-56ef-1234567890ab"))) {

			assertEquals("A bucketNamePattern takes no roleArn, externalId or kmsKeyArn: the identity broker creates each project's bucket and key.",
					refused(setting));
		}
	}

	@Test
	public void testBeforeCreateWithBucketAndBucketNamePattern() {
		storageLocation.setBucket("partner-data");

		assertEquals("Exactly one of bucket and bucketNamePattern is required.", refused(storageLocation));
	}

	@Test
	public void testBeforeCreateWithNoBucket() {
		storageLocation.setBucketNamePattern(null);

		assertEquals("Exactly one of bucket and bucketNamePattern is required.", refused(storageLocation));
	}

	@Test
	public void testBeforeCreateWithBucket() {
		when(mockStackConfig.getS3Bucket()).thenReturn("devdata.sagebase.org");

		// call under test
		processor.beforeCreate(mockUserInfo, partnerStorageLocation);

		UserSignedS3StorageLocationSetting expected = new UserSignedS3StorageLocationSetting()
				.setBucket("partner-data")
				.setBrokerUrl(BROKER_URL)
				.setUploadType(UploadType.S3);
		assertEquals(expected, partnerStorageLocation);
	}

	@Test
	public void testBeforeCreateWithBucketAndAllOptionalFields() {
		when(mockStackConfig.getS3Bucket()).thenReturn("devdata.sagebase.org");
		partnerStorageLocation.setBrokerUrl("https://broker.example.org/identity-broker/v1/ ")
				.setEndpointUrl("http://localhost.localstack.cloud:4566/")
				.setBaseKey("partner")
				.setRoleArn("arn:aws:iam::123456789012:role/partner-data")
				.setExternalId("partner-external-id")
				.setKmsKeyArn("arn:aws:kms:us-east-1:123456789012:key/1234abcd-12ab-34cd-56ef-1234567890ab");

		// call under test
		processor.beforeCreate(mockUserInfo, partnerStorageLocation);

		UserSignedS3StorageLocationSetting expected = new UserSignedS3StorageLocationSetting()
				.setBucket("partner-data")
				.setBrokerUrl("https://broker.example.org/identity-broker/v1")
				.setEndpointUrl("http://localhost.localstack.cloud:4566")
				.setBaseKey("partner")
				.setRoleArn("arn:aws:iam::123456789012:role/partner-data")
				.setExternalId("partner-external-id")
				.setKmsKeyArn("arn:aws:kms:us-east-1:123456789012:key/1234abcd-12ab-34cd-56ef-1234567890ab")
				.setUploadType(UploadType.S3);
		assertEquals(expected, partnerStorageLocation);
	}

	@Test
	public void testBeforeCreateWithSynapseBucket() {
		// User-signed keys would sit among Synapse's own {userId}/ keys, with or without a base key
		when(mockStackConfig.getS3Bucket()).thenReturn("devdata.sagebase.org");
		partnerStorageLocation.setBucket("devdata.sagebase.org").setBaseKey("user-signed");

		assertEquals("The bucket cannot be Synapse's own bucket: use a bucketNamePattern, which gives each project a bucket of its own.",
				refused(partnerStorageLocation));
		assertNull(partnerStorageLocation.getUploadType());
	}

	@Test
	public void testBeforeCreateWithInvalidBucket() {
		partnerStorageLocation.setBucket("not a bucket");

		assertEquals("Invalid bucket name.", refused(partnerStorageLocation));
	}

	@Test
	public void testBeforeCreateWithNoBrokerUrl() {
		// The generated setter refuses null for a required field, so only a mock can carry no brokerUrl
		when(mockStorageLocation.getBucketNamePattern()).thenReturn(PATTERN);
		when(mockStorageLocation.getBrokerUrl()).thenReturn(null);

		assertEquals("The brokerUrl is required.", refused(mockStorageLocation));
		verify(mockStorageLocation, never()).setUploadType(any());
	}

	@Test
	public void testBeforeCreateWithBlankBrokerUrl() {
		storageLocation.setBrokerUrl(" / ");

		assertEquals("The brokerUrl is required.", refused(storageLocation));
	}

	@Test
	public void testBeforeCreateWithMalformedBrokerUrl() {
		storageLocation.setBrokerUrl("not a url");

		assertEquals("The brokerUrl is not a valid url: not a url", refused(storageLocation));
	}

	@Test
	public void testBeforeCreateWithNonHttpBrokerUrl() {
		storageLocation.setBrokerUrl("ftp://broker.example.org/identity-broker/v1");

		assertEquals("The brokerUrl must be an http or https URL.", refused(storageLocation));
	}

	@Test
	public void testBeforeCreateWithMalformedEndpointUrl() {
		storageLocation.setEndpointUrl("not a url");

		assertEquals("The endpointUrl is not a valid url: not a url", refused(storageLocation));
	}

	@Test
	public void testBeforeCreateWithInvalidRoleArn() {
		when(mockStackConfig.getS3Bucket()).thenReturn("devdata.sagebase.org");
		partnerStorageLocation.setRoleArn("arn:aws:iam::123:user/someone");

		assertEquals("The roleArn is not a valid IAM role ARN.", refused(partnerStorageLocation));
	}

	@Test
	public void testBeforeCreateWithInvalidKmsKeyArn() {
		when(mockStackConfig.getS3Bucket()).thenReturn("devdata.sagebase.org");
		partnerStorageLocation.setKmsKeyArn("arn:aws:s3:::some-bucket");

		assertEquals("The kmsKeyArn is not a valid KMS key ARN.", refused(partnerStorageLocation));
	}

	@Test
	public void testBeforeCreateWithExternalIdAndNoRoleArn() {
		when(mockStackConfig.getS3Bucket()).thenReturn("devdata.sagebase.org");
		partnerStorageLocation.setExternalId("partner-external-id");

		assertEquals("An externalId requires a roleArn.", refused(partnerStorageLocation));
	}
}
