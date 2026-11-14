package org.sagebionetworks.repo.manager.file;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectAttributesRequest;
import software.amazon.awssdk.services.s3.model.GetObjectAttributesResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectAttributes;

@ExtendWith(MockitoExtension.class)
public class UserSignedS3ObjectAttributesClientTest {

	@Mock
	private S3Client mockS3Client;

	private UserSignedS3ObjectAttributesClient client;

	@BeforeEach
	public void before() {
		client = new UserSignedS3ObjectAttributesClient(mockS3Client);
	}

	@Test
	public void testGetObjectSize() {
		when(mockS3Client.getObjectAttributes(any(GetObjectAttributesRequest.class)))
				.thenReturn(GetObjectAttributesResponse.builder().objectSize(103L).build());

		// call under test
		Long size = client.getObjectSize("sandbox-user-signed-data", "123/987/uuid/data.csv");

		assertEquals(103L, size);
		GetObjectAttributesRequest expected = GetObjectAttributesRequest.builder().bucket("sandbox-user-signed-data")
				.key("123/987/uuid/data.csv").objectAttributes(List.of(ObjectAttributes.OBJECT_SIZE)).build();
		verify(mockS3Client).getObjectAttributes(expected);
		// GetObjectAttributes is the only call: never GetObject, HeadObject, Put or Delete
		verifyNoMoreInteractions(mockS3Client);
	}

	@Test
	public void testGetObjectSizeWithMissingObject() {
		NoSuchKeyException noSuchKey = NoSuchKeyException.builder().message("The specified key does not exist.").build();
		when(mockS3Client.getObjectAttributes(any(GetObjectAttributesRequest.class))).thenThrow(noSuchKey);

		NoSuchKeyException result = assertThrows(NoSuchKeyException.class, () -> {
			// call under test
			client.getObjectSize("sandbox-user-signed-data", "123/987/uuid/missing.csv");
		});

		assertSame(noSuchKey, result);
		verifyNoMoreInteractions(mockS3Client);
	}
}
