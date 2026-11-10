package org.sagebionetworks.repo.manager.storagelocation.processors;

import org.sagebionetworks.repo.manager.storagelocation.StorageLocationProcessor;
import org.sagebionetworks.repo.manager.storagelocation.r2.R2BucketResolver;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.file.UploadType;
import org.sagebionetworks.repo.model.project.ExternalS3StorageLocationSetting;
import org.sagebionetworks.repo.model.project.StorageLocationSetting;
import org.sagebionetworks.util.ValidateArgument;
import org.springframework.stereotype.Service;

@Service
public class ExternalS3StorageLocationProcessor implements StorageLocationProcessor<ExternalS3StorageLocationSetting> {

	private final R2BucketResolver r2BucketResolver;

	public ExternalS3StorageLocationProcessor(R2BucketResolver r2BucketResolver) {
		this.r2BucketResolver = r2BucketResolver;
	}

	@Override
	public boolean supports(Class<? extends StorageLocationSetting> storageLocationClass) {
		return ExternalS3StorageLocationSetting.class.isAssignableFrom(storageLocationClass);
	}

	@Override
	public void beforeCreate(UserInfo userInfo, ExternalS3StorageLocationSetting storageLocation) {
		// Every S3 call for the name of a linked R2 bucket goes to R2.
		ValidateArgument.requirement(r2BucketResolver.getLinkedBucket(storageLocation.getBucket()).isEmpty(), "The bucket '"
				+ storageLocation.getBucket() + "' has the name of a Cloudflare R2 bucket linked to Synapse, so it cannot be linked as an S3 bucket.");
		storageLocation.setUploadType(UploadType.S3);
	}

}
