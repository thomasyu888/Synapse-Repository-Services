package org.sagebionetworks.repo.manager.file;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.sagebionetworks.repo.model.StorageLocationDAO;
import org.sagebionetworks.repo.model.project.StorageLocationSetting;
import org.sagebionetworks.repo.model.project.UserSignedS3StorageLocationSetting;
import org.sagebionetworks.repo.web.NotFoundException;

/**
 * Rules shared by every code path that must treat a {@link UserSignedS3StorageLocationSetting} differently: Synapse
 * holds no credentials that can read or write such a bucket, so clients sign their own requests with credentials from
 * the storage location's identity broker.
 * <p>
 * Objects live in one of two layouts. With a bucketNamePattern, each project has a bucket of its own and the objects
 * are under {userId}/ in it. With a bucket, that one bucket holds every project, under {baseKey/}{projectId}/{userId}/.
 */
public class UserSignedStorageUtils {

	public static final String USER_SIGNED_STORAGE = "USER_SIGNED_STORAGE";

	/** Where a project's numeric id goes in a bucketNamePattern. */
	public static final String PROJECT_ID_PLACEHOLDER = "{projectId}";

	private static final String SEPARATOR = "/";
	private static final String PROJECT_ID = "[1-9]\\d*";
	private static final Pattern BUCKET_NAME = Pattern.compile("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$");
	private static final Pattern IP_ADDRESS = Pattern.compile("^\\d+\\.\\d+\\.\\d+\\.\\d+$");
	/** A pattern must make a valid name for any project id, up to the longest a Java long can be. */
	private static final List<String> SAMPLE_PROJECT_IDS = List.of("1", String.valueOf(Long.MAX_VALUE));

	/**
	 * @return The storage location with the given id when it is a {@link UserSignedS3StorageLocationSetting}; empty
	 *         for null, the default Synapse storage location, any other type, or a storage location that does not
	 *         exist (which leaves the behavior of the caller for those unchanged)
	 */
	public static Optional<UserSignedS3StorageLocationSetting> findUserSignedStorageLocation(StorageLocationDAO storageLocationDao,
			Long storageLocationId) {
		if (storageLocationId == null || StorageLocationDAO.DEFAULT_STORAGE_LOCATION_ID.equals(storageLocationId)) {
			return Optional.empty();
		}
		StorageLocationSetting storageLocation;
		try {
			storageLocation = storageLocationDao.get(storageLocationId);
		} catch (NotFoundException e) {
			return Optional.empty();
		}
		if (storageLocation instanceof UserSignedS3StorageLocationSetting) {
			return Optional.of((UserSignedS3StorageLocationSetting) storageLocation);
		}
		return Optional.empty();
	}

	/**
	 * @return The message that tells a client to sign its own request, e.g. "USER_SIGNED_STORAGE: request credentials
	 *         from http://broker/identity-broker/v1"
	 */
	public static String credentialsRequiredMessage(UserSignedS3StorageLocationSetting storageLocation) {
		return USER_SIGNED_STORAGE + ": request credentials from " + storageLocation.getBrokerUrl();
	}

	/**
	 * @return The message that refuses a multipart upload or copy into a user-signed storage location, or from one
	 */
	public static String multipartNotSupportedMessage(UserSignedS3StorageLocationSetting storageLocation) {
		return USER_SIGNED_STORAGE + ": multipart upload and copy through Synapse are not supported for this storage location;"
				+ " request credentials from " + storageLocation.getBrokerUrl()
				+ ", upload to S3 directly and register the file with POST /externalFileHandle/s3";
	}

	/**
	 * @return True when each project has a bucket of its own, named from the storage location's bucketNamePattern
	 */
	public static boolean hasProjectBuckets(UserSignedS3StorageLocationSetting storageLocation) {
		return storageLocation.getBucketNamePattern() != null;
	}

	/**
	 * @return The bucket that holds the project's objects: the project's own bucket with a bucketNamePattern, else the
	 *         storage location's one bucket
	 */
	public static String getBucket(UserSignedS3StorageLocationSetting storageLocation, Long projectId) {
		return hasProjectBuckets(storageLocation)
				? storageLocation.getBucketNamePattern().replace(PROJECT_ID_PLACEHOLDER, projectId.toString())
				: storageLocation.getBucket();
	}

	/**
	 * @return True if the bucket is one of the storage location's: a project's bucket from its bucketNamePattern, or
	 *         its one bucket
	 */
	public static boolean isBucketOf(UserSignedS3StorageLocationSetting storageLocation, String bucket) {
		if (bucket == null) {
			return false;
		}
		if (!hasProjectBuckets(storageLocation)) {
			return bucket.equals(storageLocation.getBucket());
		}
		return getProjectIdOfBucket(storageLocation.getBucketNamePattern(), bucket).isPresent();
	}

	/**
	 * @return The project id that the bucketNamePattern gives the bucket, or empty when the pattern cannot make it
	 */
	public static Optional<Long> getProjectIdOfBucket(String bucketNamePattern, String bucket) {
		int at = bucketNamePattern.indexOf(PROJECT_ID_PLACEHOLDER);
		Pattern bucketPattern = Pattern.compile(Pattern.quote(bucketNamePattern.substring(0, at)) + "(" + PROJECT_ID + ")"
				+ Pattern.quote(bucketNamePattern.substring(at + PROJECT_ID_PLACEHOLDER.length())));
		Matcher matcher = bucketPattern.matcher(bucket);
		if (!matcher.matches()) {
			return Optional.empty();
		}
		try {
			return Optional.of(Long.valueOf(matcher.group(1)));
		} catch (NumberFormatException tooLong) {
			return Optional.empty();
		}
	}

	/**
	 * @return The prefix of a project's objects in its bucket: empty in the project's own bucket, else
	 *         {baseKey/}{projectId}/
	 */
	public static String getProjectPrefix(UserSignedS3StorageLocationSetting storageLocation, Long projectId) {
		return hasProjectBuckets(storageLocation) ? "" : getBasePrefix(storageLocation) + projectId + SEPARATOR;
	}

	/**
	 * @return The key prefix a user writes under in a project: {userId}/ in the project's own bucket, else
	 *         {baseKey/}{projectId}/{userId}/
	 */
	public static String getKeyPrefix(UserSignedS3StorageLocationSetting storageLocation, Long projectId, Long userId) {
		return getProjectPrefix(storageLocation, projectId) + userId + SEPARATOR;
	}

	/**
	 * @return The key prefix a user writes under, as a message shows it: "{userId}/", or
	 *         "{baseKey/}{projectId}/{userId}/" with the project left as a placeholder
	 */
	public static String describeKeyPrefix(UserSignedS3StorageLocationSetting storageLocation, Long userId) {
		return (hasProjectBuckets(storageLocation) ? "" : getBasePrefix(storageLocation) + PROJECT_ID_PLACEHOLDER + SEPARATOR)
				+ userId + SEPARATOR;
	}

	/**
	 * @return True if the key is the user's prefix followed by at least one more character, the only keys the user's
	 *         broker sessions can write: {userId}/... in a project's own bucket, else {baseKey/}{some projectId}/{userId}/...
	 */
	public static boolean isKeyOfUser(UserSignedS3StorageLocationSetting storageLocation, String key, Long userId) {
		String projectPrefix = hasProjectBuckets(storageLocation) ? ""
				: Pattern.quote(getBasePrefix(storageLocation)) + PROJECT_ID + SEPARATOR;
		Pattern userKeyPattern = Pattern.compile("^" + projectPrefix + Pattern.quote(userId.toString()) + SEPARATOR + ".+$",
				Pattern.DOTALL);
		return key != null && userKeyPattern.matcher(key).matches();
	}

	/**
	 * @return True if the pattern holds {@value #PROJECT_ID_PLACEHOLDER} exactly once and makes a valid S3 bucket name
	 *         for any project id
	 */
	public static boolean isValidBucketNamePattern(String bucketNamePattern) {
		int first = bucketNamePattern.indexOf(PROJECT_ID_PLACEHOLDER);
		if (first < 0 || first != bucketNamePattern.lastIndexOf(PROJECT_ID_PLACEHOLDER)) {
			return false;
		}
		return SAMPLE_PROJECT_IDS.stream().allMatch(id -> isValidBucketName(bucketNamePattern.replace(PROJECT_ID_PLACEHOLDER, id)));
	}

	/**
	 * @return True for a name that S3's rules allow for a general purpose bucket
	 */
	public static boolean isValidBucketName(String bucket) {
		return BUCKET_NAME.matcher(bucket).matches() && !bucket.contains("..") && !IP_ADDRESS.matcher(bucket).matches()
				&& !bucket.startsWith("xn--") && !bucket.startsWith("sthree-") && !bucket.endsWith("-s3alias")
				&& !bucket.endsWith("--ol-s3");
	}

	private static String getBasePrefix(UserSignedS3StorageLocationSetting storageLocation) {
		String baseKey = storageLocation.getBaseKey();
		return StringUtils.isEmpty(baseKey) ? "" : baseKey + SEPARATOR;
	}

}
