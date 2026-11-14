package org.sagebionetworks.repo.manager.storagelocation.processors;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

import org.sagebionetworks.repo.manager.storagelocation.StorageLocationProcessor;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.dbo.dao.StorageLocationUtils;
import org.sagebionetworks.repo.model.file.UploadType;
import org.sagebionetworks.repo.model.project.StorageLocationSetting;
import org.sagebionetworks.repo.model.project.UserSignedS3StorageLocationSetting;
import org.sagebionetworks.util.ValidateArgument;
import org.springframework.stereotype.Service;

import com.google.common.net.InternetDomainName;

/**
 * Validates a {@link UserSignedS3StorageLocationSetting}. Synapse has no access to the bucket of this storage
 * location (users sign their own requests with credentials from the identity broker), so unlike
 * {@link BucketOwnerStorageLocationProcessor} there is no owner.txt check: only the shape of the setting is
 * validated.
 */
@Service
public class UserSignedS3StorageLocationProcessor implements StorageLocationProcessor<UserSignedS3StorageLocationSetting> {

	private static final Pattern ROLE_ARN = Pattern.compile("^arn:aws[a-z-]*:iam::\\d{12}:role/[\\w+=,.@/-]+$");
	private static final Pattern KMS_KEY_ARN = Pattern.compile("^arn:aws[a-z-]*:kms:[a-z0-9-]+:\\d{12}:(key|alias)/[\\w/-]+$");

	@Override
	public boolean supports(Class<? extends StorageLocationSetting> storageLocationClass) {
		return UserSignedS3StorageLocationSetting.class.isAssignableFrom(storageLocationClass);
	}

	@Override
	public void beforeCreate(UserInfo userInfo, UserSignedS3StorageLocationSetting storageLocation) {
		ValidateArgument.required(storageLocation.getBucket(), "The bucket name");
		// A valid bucket name must also be a valid domain name
		ValidateArgument.requirement(InternetDomainName.isValid(storageLocation.getBucket()), "Invalid bucket name.");

		String brokerUrl = StorageLocationUtils.sanitizeEndpointUrl(storageLocation.getBrokerUrl());
		ValidateArgument.required(brokerUrl, "The brokerUrl");
		validateHttpUrl(brokerUrl, "brokerUrl");
		storageLocation.setBrokerUrl(brokerUrl);

		String endpointUrl = StorageLocationUtils.sanitizeEndpointUrl(storageLocation.getEndpointUrl());
		if (endpointUrl != null) {
			validateHttpUrl(endpointUrl, "endpointUrl");
		}
		storageLocation.setEndpointUrl(endpointUrl);

		if (storageLocation.getRoleArn() != null) {
			ValidateArgument.requirement(ROLE_ARN.matcher(storageLocation.getRoleArn()).matches(),
					"The roleArn is not a valid IAM role ARN.");
		}
		if (storageLocation.getKmsKeyArn() != null) {
			ValidateArgument.requirement(KMS_KEY_ARN.matcher(storageLocation.getKmsKeyArn()).matches(),
					"The kmsKeyArn is not a valid KMS key ARN.");
		}
		if (storageLocation.getExternalId() != null) {
			ValidateArgument.requirement(storageLocation.getRoleArn() != null, "An externalId requires a roleArn.");
		}

		storageLocation.setUploadType(UploadType.S3);
	}

	static void validateHttpUrl(String url, String fieldName) {
		ValidateArgument.validUrl(url, "The " + fieldName);
		try {
			String scheme = new URI(url).getScheme();
			ValidateArgument.requirement("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme),
					"The " + fieldName + " must be an http or https URL.");
		} catch (URISyntaxException e) {
			throw new IllegalArgumentException("The " + fieldName + " is malformed: " + e.getMessage(), e);
		}
	}

}
