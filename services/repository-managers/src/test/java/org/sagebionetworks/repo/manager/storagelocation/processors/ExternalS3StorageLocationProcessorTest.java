package org.sagebionetworks.repo.manager.storagelocation.processors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.repo.manager.storagelocation.r2.R2Bucket;
import org.sagebionetworks.repo.manager.storagelocation.r2.R2BucketResolver;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.file.UploadType;
import org.sagebionetworks.repo.model.project.ExternalS3StorageLocationSetting;
import org.sagebionetworks.repo.model.project.StorageLocationSetting;

@ExtendWith(MockitoExtension.class)
public class ExternalS3StorageLocationProcessorTest {
	
	@InjectMocks
	private ExternalS3StorageLocationProcessor processor;

	@Mock
	private ExternalS3StorageLocationSetting mockStorageLocation;
	
	@Mock
	private StorageLocationSetting mockUnsupportedStorageLocation;

	@Mock
	private UserInfo mockUserInfo;

	@Mock
	private R2BucketResolver mockR2BucketResolver;

	@Test
	public void testSupports() {
		assertTrue(processor.supports(mockStorageLocation.getClass()));
	}
	
	@Test
	public void testSupportsFalse() {
		assertFalse(processor.supports(mockUnsupportedStorageLocation.getClass()));
	}
	
	@Test
	public void testBeforeCreate() throws IOException {
		when(mockStorageLocation.getBucket()).thenReturn("bucket");
		when(mockR2BucketResolver.getLinkedBucket("bucket")).thenReturn(Optional.empty());

		// Call under test
		processor.beforeCreate(mockUserInfo, mockStorageLocation);

		verify(mockStorageLocation).setUploadType(UploadType.S3);
	}

	@Test
	public void testBeforeCreateWithNameOfLinkedR2Bucket() {
		when(mockStorageLocation.getBucket()).thenReturn("bucket");
		when(mockR2BucketResolver.getLinkedBucket("bucket"))
				.thenReturn(Optional.of(new R2Bucket("c6f0385635f2d7cd6dbab33653562fee", "default", "bucket")));

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// Call under test
			processor.beforeCreate(mockUserInfo, mockStorageLocation);
		}).getMessage();

		assertEquals("The bucket 'bucket' has the name of a Cloudflare R2 bucket linked to Synapse, so it cannot be linked as an S3 bucket.", message);
		verify(mockStorageLocation, never()).setUploadType(UploadType.S3);
	}
}
