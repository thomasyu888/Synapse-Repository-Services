package org.sagebionetworks.repo.manager.storagelocation.processors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.file.UploadType;
import org.sagebionetworks.repo.model.project.ExternalS3StorageLocationSetting;
import org.sagebionetworks.repo.model.project.UserSignedS3StorageLocationSetting;

@ExtendWith(MockitoExtension.class)
public class UserSignedS3StorageLocationProcessorTest {

	@InjectMocks
	private UserSignedS3StorageLocationProcessor processor;

	@Mock
	private UserInfo mockUserInfo;

	@Mock
	private UserSignedS3StorageLocationSetting mockStorageLocation;

	private UserSignedS3StorageLocationSetting storageLocation;

	@BeforeEach
	public void before() {
		storageLocation = new UserSignedS3StorageLocationSetting()
				.setBucket("sandbox-user-signed-data")
				.setBrokerUrl("http://127.0.0.1:8190/identity-broker/v1");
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
	public void testBeforeCreate() {
		// call under test
		processor.beforeCreate(mockUserInfo, storageLocation);

		UserSignedS3StorageLocationSetting expected = new UserSignedS3StorageLocationSetting()
				.setBucket("sandbox-user-signed-data")
				.setBrokerUrl("http://127.0.0.1:8190/identity-broker/v1")
				.setUploadType(UploadType.S3);
		assertEquals(expected, storageLocation);
	}

	@Test
	public void testBeforeCreateWithAllOptionalFields() {
		storageLocation.setBrokerUrl("https://broker.example.org/identity-broker/v1/ ")
				.setEndpointUrl("http://localhost.localstack.cloud:4566/")
				.setRoleArn("arn:aws:iam::123456789012:role/partner-data")
				.setExternalId("partner-external-id")
				.setKmsKeyArn("arn:aws:kms:us-east-1:123456789012:key/1234abcd-12ab-34cd-56ef-1234567890ab");

		// call under test
		processor.beforeCreate(mockUserInfo, storageLocation);

		UserSignedS3StorageLocationSetting expected = new UserSignedS3StorageLocationSetting()
				.setBucket("sandbox-user-signed-data")
				.setBrokerUrl("https://broker.example.org/identity-broker/v1")
				.setEndpointUrl("http://localhost.localstack.cloud:4566")
				.setRoleArn("arn:aws:iam::123456789012:role/partner-data")
				.setExternalId("partner-external-id")
				.setKmsKeyArn("arn:aws:kms:us-east-1:123456789012:key/1234abcd-12ab-34cd-56ef-1234567890ab")
				.setUploadType(UploadType.S3);
		assertEquals(expected, storageLocation);
	}

	@Test
	public void testBeforeCreateWithNoBucket() {
		// The generated setter refuses null for a required field, so only a mock can carry no bucket
		when(mockStorageLocation.getBucket()).thenReturn(null);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, mockStorageLocation);
		}).getMessage();

		assertEquals("The bucket name is required.", message);
	}

	@Test
	public void testBeforeCreateWithInvalidBucket() {
		storageLocation.setBucket("not a bucket");

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, storageLocation);
		}).getMessage();

		assertEquals("Invalid bucket name.", message);
	}

	@Test
	public void testBeforeCreateWithNoBrokerUrl() {
		// The generated setter refuses null for a required field, so only a mock can carry no brokerUrl
		when(mockStorageLocation.getBucket()).thenReturn("sandbox-user-signed-data");
		when(mockStorageLocation.getBrokerUrl()).thenReturn(null);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, mockStorageLocation);
		}).getMessage();

		assertEquals("The brokerUrl is required.", message);
		verify(mockStorageLocation, never()).setUploadType(any());
	}

	@Test
	public void testBeforeCreateWithBlankBrokerUrl() {
		storageLocation.setBrokerUrl(" / ");

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, storageLocation);
		}).getMessage();

		assertEquals("The brokerUrl is required.", message);
	}

	@Test
	public void testBeforeCreateWithMalformedBrokerUrl() {
		storageLocation.setBrokerUrl("not a url");

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, storageLocation);
		}).getMessage();

		assertEquals("The brokerUrl is not a valid url: not a url", message);
	}

	@Test
	public void testBeforeCreateWithNonHttpBrokerUrl() {
		storageLocation.setBrokerUrl("ftp://broker.example.org/identity-broker/v1");

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, storageLocation);
		}).getMessage();

		assertEquals("The brokerUrl must be an http or https URL.", message);
	}

	@Test
	public void testBeforeCreateWithMalformedEndpointUrl() {
		storageLocation.setEndpointUrl("not a url");

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, storageLocation);
		}).getMessage();

		assertEquals("The endpointUrl is not a valid url: not a url", message);
	}

	@Test
	public void testBeforeCreateWithInvalidRoleArn() {
		storageLocation.setRoleArn("arn:aws:iam::123:user/someone");

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, storageLocation);
		}).getMessage();

		assertEquals("The roleArn is not a valid IAM role ARN.", message);
	}

	@Test
	public void testBeforeCreateWithInvalidKmsKeyArn() {
		storageLocation.setKmsKeyArn("arn:aws:s3:::some-bucket");

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, storageLocation);
		}).getMessage();

		assertEquals("The kmsKeyArn is not a valid KMS key ARN.", message);
	}

	@Test
	public void testBeforeCreateWithExternalIdAndNoRoleArn() {
		storageLocation.setExternalId("partner-external-id");

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUserInfo, storageLocation);
		}).getMessage();

		assertEquals("An externalId requires a roleArn.", message);
	}
}
