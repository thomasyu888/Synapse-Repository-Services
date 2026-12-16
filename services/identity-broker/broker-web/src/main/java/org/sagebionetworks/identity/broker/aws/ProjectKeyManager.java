package org.sagebionetworks.identity.broker.aws;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.AlreadyExistsException;
import software.amazon.awssdk.services.kms.model.CreateAliasRequest;
import software.amazon.awssdk.services.kms.model.CreateKeyRequest;
import software.amazon.awssdk.services.kms.model.CreateKeyResponse;
import software.amazon.awssdk.services.kms.model.DescribeKeyRequest;
import software.amazon.awssdk.services.kms.model.KeySpec;
import software.amazon.awssdk.services.kms.model.KeyUsageType;
import software.amazon.awssdk.services.kms.model.NotFoundException;
import software.amazon.awssdk.services.kms.model.Tag;

/**
 * Gets or creates a project's KMS key, alias
 * {@code alias/synapse/project/syn{projectId}}, tag
 * {@code synapseProjectId={projectId}}, with {@link KeyPolicyFactory}'s policy.
 */
public class ProjectKeyManager {

	private static final Logger LOG = System.getLogger(ProjectKeyManager.class.getName());

	public static final String TAG_PROJECT = "synapseProjectId";

	private final KmsClient kms;
	private final String brokerPrincipalArn;
	private final String userDataRoleArn;
	private final Map<String, String> cache = new ConcurrentHashMap<>();

	public ProjectKeyManager(KmsClient kms, String brokerPrincipalArn, String userDataRoleArn) {
		this.kms = kms;
		this.brokerPrincipalArn = brokerPrincipalArn;
		this.userDataRoleArn = userDataRoleArn;
	}

	public static String aliasFor(String projectId) {
		return "alias/synapse/project/syn" + projectId;
	}

	/** @return the key's ARN */
	public String getOrCreateProjectKey(String projectId) {
		return cache.computeIfAbsent(projectId, this::lookupOrCreate);
	}

	private String lookupOrCreate(String projectId) {
		String alias = aliasFor(projectId);
		String existing = describe(alias);
		if (existing != null) {
			return existing;
		}
		CreateKeyResponse created = kms.createKey(CreateKeyRequest.builder()
				.description("Synapse project syn" + projectId + ": user-signed data")
				.keyUsage(KeyUsageType.ENCRYPT_DECRYPT)
				.keySpec(KeySpec.SYMMETRIC_DEFAULT)
				.policy(KeyPolicyFactory.build(projectId, brokerPrincipalArn, userDataRoleArn))
				.tags(Tag.builder().tagKey(TAG_PROJECT).tagValue(projectId).build())
				.build());
		String keyId = created.keyMetadata().keyId();
		try {
			kms.createAlias(CreateAliasRequest.builder().aliasName(alias).targetKeyId(keyId).build());
		} catch (AlreadyExistsException race) {
			// Another request created the alias first: use its key. The extra key stays unused.
			LOG.log(Level.WARNING, "Alias {0} appeared concurrently; key {1} is unused", alias, keyId);
			String winner = describe(alias);
			if (winner != null) {
				return winner;
			}
			throw race;
		}
		LOG.log(Level.INFO, "Created KMS key {0} for project syn{1}", created.keyMetadata().arn(), projectId);
		return created.keyMetadata().arn();
	}

	private String describe(String alias) {
		try {
			return kms.describeKey(DescribeKeyRequest.builder().keyId(alias).build()).keyMetadata().arn();
		} catch (NotFoundException e) {
			return null;
		}
	}
}
