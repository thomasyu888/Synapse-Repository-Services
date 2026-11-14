package org.sagebionetworks.repo.manager.file;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.repo.model.StorageLocationDAO;
import org.sagebionetworks.repo.model.project.ExternalS3StorageLocationSetting;
import org.sagebionetworks.repo.model.project.UserSignedS3StorageLocationSetting;
import org.sagebionetworks.repo.web.NotFoundException;

@ExtendWith(MockitoExtension.class)
public class UserSignedStorageUtilsTest {

	@Mock
	private StorageLocationDAO mockStorageLocationDao;

	private UserSignedS3StorageLocationSetting storageLocation;

	@BeforeEach
	public void before() {
		storageLocation = new UserSignedS3StorageLocationSetting()
				.setBucket("sandbox-user-signed-data")
				.setBrokerUrl("http://127.0.0.1:8190/identity-broker/v1");
	}

	@Test
	public void testFindUserSignedStorageLocation() {
		when(mockStorageLocationDao.get(7777L)).thenReturn(storageLocation);

		// call under test
		assertEquals(Optional.of(storageLocation), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao, 7777L));
	}

	@Test
	public void testFindUserSignedStorageLocationWithOtherType() {
		when(mockStorageLocationDao.get(987L)).thenReturn(new ExternalS3StorageLocationSetting());

		// call under test
		assertEquals(Optional.empty(), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao, 987L));
	}

	@Test
	public void testFindUserSignedStorageLocationWithMissingStorageLocation() {
		when(mockStorageLocationDao.get(987L)).thenThrow(new NotFoundException("gone"));

		// call under test
		assertEquals(Optional.empty(), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao, 987L));
	}

	@Test
	public void testFindUserSignedStorageLocationWithNullOrDefault() {
		// call under test
		assertEquals(Optional.empty(), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao, null));
		assertEquals(Optional.empty(), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao,
				StorageLocationDAO.DEFAULT_STORAGE_LOCATION_ID));

		verifyNoInteractions(mockStorageLocationDao);
	}

	@Test
	public void testCredentialsRequiredMessage() {
		// call under test
		assertEquals("USER_SIGNED_STORAGE: request credentials from http://127.0.0.1:8190/identity-broker/v1",
				UserSignedStorageUtils.credentialsRequiredMessage(storageLocation));
	}

	@Test
	public void testGetKeyPrefix() {
		// call under test
		assertEquals("123/987/", UserSignedStorageUtils.getKeyPrefix(storageLocation, 123L, 987L));
	}

	@Test
	public void testGetKeyPrefixWithBaseKey() {
		storageLocation.setBaseKey("partner/data");

		// call under test
		assertEquals("partner/data/123/987/", UserSignedStorageUtils.getKeyPrefix(storageLocation, 123L, 987L));
	}

	@Test
	public void testIsKeyOfUser() {
		// call under test
		assertTrue(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/9876/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/98/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/987/", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "syn123/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "/123/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, null, 987L));
	}

	@Test
	public void testIsKeyOfUserWithBaseKey() {
		storageLocation.setBaseKey("base.key");

		// call under test
		assertTrue(UserSignedStorageUtils.isKeyOfUser(storageLocation, "base.key/123/987/uuid/data.csv", 987L));
		// the base key is matched literally, not as a pattern
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "baseXkey/123/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/987/uuid/data.csv", 987L));
	}
}
