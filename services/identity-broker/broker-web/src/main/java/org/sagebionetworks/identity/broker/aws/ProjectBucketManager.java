package org.sagebionetworks.identity.broker.aws;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.sagebionetworks.identity.broker.config.BrokerConfig;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortIncompleteMultipartUpload;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.BucketLifecycleConfiguration;
import software.amazon.awssdk.services.s3.model.BucketLocationConstraint;
import software.amazon.awssdk.services.s3.model.CORSConfiguration;
import software.amazon.awssdk.services.s3.model.CORSRule;
import software.amazon.awssdk.services.s3.model.CreateBucketConfiguration;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.ExpirationStatus;
import software.amazon.awssdk.services.s3.model.GetBucketLocationRequest;
import software.amazon.awssdk.services.s3.model.LifecycleRule;
import software.amazon.awssdk.services.s3.model.LifecycleRuleFilter;
import software.amazon.awssdk.services.s3.model.ObjectOwnership;
import software.amazon.awssdk.services.s3.model.OwnershipControls;
import software.amazon.awssdk.services.s3.model.OwnershipControlsRule;
import software.amazon.awssdk.services.s3.model.PublicAccessBlockConfiguration;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.PutBucketEncryptionRequest;
import software.amazon.awssdk.services.s3.model.PutBucketLifecycleConfigurationRequest;
import software.amazon.awssdk.services.s3.model.PutBucketOwnershipControlsRequest;
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest;
import software.amazon.awssdk.services.s3.model.PutBucketTaggingRequest;
import software.amazon.awssdk.services.s3.model.PutPublicAccessBlockRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;
import software.amazon.awssdk.services.s3.model.ServerSideEncryptionByDefault;
import software.amazon.awssdk.services.s3.model.ServerSideEncryptionConfiguration;
import software.amazon.awssdk.services.s3.model.ServerSideEncryptionRule;
import software.amazon.awssdk.services.s3.model.Tag;
import software.amazon.awssdk.services.s3.model.Tagging;

/**
 * Gets or creates a project's own bucket, named from the broker's template ({@code BROKER_PROJECT_BUCKET_TEMPLATE},
 * e.g. {@code sandbox-project-{projectId}}), and applies its settings, once per project and broker process:
 * <ul>
 * <li>object ownership BucketOwnerEnforced and the public access block;</li>
 * <li>default encryption SSE-KMS with the project's key, without a bucket key, so S3 calls KMS with the object's own
 * encryption context ({@code synapseProjectId}), which the project key's policy and the user-data role require;</li>
 * <li>CORS for the web client's origins, exposing ETag for multipart uploads;</li>
 * <li>a lifecycle rule that aborts multipart uploads left incomplete;</li>
 * <li>tags {@value #TAG_PROJECT} and {@value #TAG_STACK};</li>
 * <li>the policy of {@link BucketPolicyFactory}, which admits the migration principal while the project's migration
 * window is open ({@link #applyPolicy(String)} writes it again when the window opens or closes).</li>
 * </ul>
 * Creating is idempotent and safe to race: a bucket that already exists, or that another request creates first, is
 * set up again with the same settings.
 */
public class ProjectBucketManager {

	private static final Logger LOG = System.getLogger(ProjectBucketManager.class.getName());

	/** Where the project's numeric id goes in the bucket name template. */
	public static final String PROJECT_ID = "{projectId}";
	public static final String TAG_PROJECT = ProjectKeyManager.TAG_PROJECT;
	public static final String TAG_STACK = "synapseStack";
	public static final String ABORT_MULTIPART_RULE_ID = "AbortIncompleteMultipartUploads";
	public static final int ABORT_MULTIPART_DAYS = 7;

	private static final Pattern BUCKET_NAME = Pattern.compile("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$");
	private static final Pattern IP_ADDRESS = Pattern.compile("^\\d+\\.\\d+\\.\\d+\\.\\d+$");
	/** The longest project id a template must fit: the number of digits of a Java long. */
	private static final String LONGEST_PROJECT_ID = String.valueOf(Long.MAX_VALUE);

	/** The bucket of a project, and whether this call created it. */
	public record ProjectBucket(String name, boolean created) {
	}

	private final S3Client s3;
	private final String template;
	private final String region;
	private final String stack;
	private final List<String> corsOrigins;
	private final BucketPolicyFactory.Principals principals;
	private final boolean requireTls;
	private final BucketPolicyFactory.MigrationAccess migration;
	private final MigrationWindows windows;
	private final Map<String, String> ready = new ConcurrentHashMap<>();

	public ProjectBucketManager(S3Client s3, BrokerConfig config) {
		this(s3, config, MigrationWindows.NONE);
	}

	public ProjectBucketManager(S3Client s3, BrokerConfig config, MigrationWindows windows) {
		this.s3 = s3;
		this.template = config.projectBucketTemplate();
		this.region = config.region();
		this.stack = config.stack();
		this.corsOrigins = config.corsOrigins().stream().sorted().toList();
		this.principals = new BucketPolicyFactory.Principals(config.userDataRoleArnPatterns(),
				config.backendPrincipalArns(), config.brokerPrincipalArnPatterns());
		this.requireTls = config.s3RequireTls();
		this.migration = new BucketPolicyFactory.MigrationAccess(config.migrationPrincipalArnPatterns(),
				config.migrationSourceIdentity());
		this.windows = windows;
	}

	/**
	 * Writes the project's bucket policy again, with the migration principal if the project's migration window is
	 * open now and without it otherwise. The bucket must exist ({@link #ensureProjectBucket(String, String)}).
	 *
	 * @return the policy written
	 * @throws ProjectBucketException naming the S3 call that failed
	 */
	public String applyPolicy(String projectId) {
		String name = bucketName(projectId);
		String policy = policy(name, projectId);
		call(name, "PutBucketPolicy", () -> s3.putBucketPolicy(PutBucketPolicyRequest.builder().bucket(name)
				.policy(policy).build()));
		return policy;
	}

	private String policy(String name, String projectId) {
		return BucketPolicyFactory.build(name, projectId, principals, requireTls,
				windows.isOpen(projectId) ? migration : null);
	}

	/**
	 * @throws IllegalArgumentException unless the template holds {@value #PROJECT_ID} once and makes a valid S3 bucket
	 *                                  name for any project id
	 */
	public static void validateTemplate(String template) {
		if (template == null || template.indexOf(PROJECT_ID) < 0 || template.indexOf(PROJECT_ID) != template.lastIndexOf(PROJECT_ID)) {
			throw new IllegalArgumentException("The project bucket template must hold " + PROJECT_ID + " exactly once: " + template);
		}
		for (String id : List.of("1", LONGEST_PROJECT_ID)) {
			String name = template.replace(PROJECT_ID, id);
			if (!isValidBucketName(name)) {
				throw new IllegalArgumentException("The project bucket template " + template + " does not make a valid S3 bucket name: " + name);
			}
		}
	}

	/** S3's rules for general purpose bucket names. */
	static boolean isValidBucketName(String name) {
		return BUCKET_NAME.matcher(name).matches() && !name.contains("..") && !IP_ADDRESS.matcher(name).matches()
				&& !name.startsWith("xn--") && !name.startsWith("sthree-") && !name.endsWith("-s3alias")
				&& !name.endsWith("--ol-s3");
	}

	/** @return the name of the project's bucket, from the broker's template */
	public String bucketName(String projectId) {
		return template.replace(PROJECT_ID, projectId);
	}

	/**
	 * Creates the project's bucket when it does not exist, and applies its settings the first time this process sees
	 * the project.
	 *
	 * @param kmsKeyArn the project's key, the bucket's default encryption
	 * @throws ProjectBucketException naming the S3 call that failed
	 */
	public ProjectBucket ensureProjectBucket(String projectId, String kmsKeyArn) {
		String name = bucketName(projectId);
		boolean[] created = { false };
		ready.computeIfAbsent(projectId, id -> {
			created[0] = createIfMissing(name);
			configure(name, id, kmsKeyArn);
			return name;
		});
		return new ProjectBucket(name, created[0]);
	}

	private boolean createIfMissing(String name) {
		try {
			s3.getBucketLocation(GetBucketLocationRequest.builder().bucket(name).build());
			return false;
		} catch (S3Exception e) {
			if (e.statusCode() != 404) {
				// 403: the name is another account's, or this broker may not see it.
				throw new ProjectBucketException(name, "GetBucketLocation", e);
			}
		} catch (SdkException e) {
			throw new ProjectBucketException(name, "GetBucketLocation", e);
		}
		CreateBucketRequest.Builder create = CreateBucketRequest.builder().bucket(name)
				.objectOwnership(ObjectOwnership.BUCKET_OWNER_ENFORCED);
		if (!"us-east-1".equals(region)) {
			create.createBucketConfiguration(CreateBucketConfiguration.builder()
					.locationConstraint(BucketLocationConstraint.fromValue(region)).build());
		}
		try {
			s3.createBucket(create.build());
		} catch (BucketAlreadyOwnedByYouException race) {
			// Another request created it first: set it up all the same.
			return false;
		} catch (BucketAlreadyExistsException taken) {
			throw new ProjectBucketException(name, "CreateBucket", taken);
		} catch (SdkException e) {
			throw new ProjectBucketException(name, "CreateBucket", e);
		}
		LOG.log(Level.INFO, "Created bucket {0}", name);
		return true;
	}

	private void configure(String name, String projectId, String kmsKeyArn) {
		call(name, "PutBucketOwnershipControls", () -> s3.putBucketOwnershipControls(PutBucketOwnershipControlsRequest
				.builder().bucket(name).ownershipControls(OwnershipControls.builder()
						.rules(OwnershipControlsRule.builder().objectOwnership(ObjectOwnership.BUCKET_OWNER_ENFORCED).build())
						.build())
				.build()));
		call(name, "PutPublicAccessBlock", () -> s3.putPublicAccessBlock(PutPublicAccessBlockRequest.builder().bucket(name)
				.publicAccessBlockConfiguration(PublicAccessBlockConfiguration.builder().blockPublicAcls(true)
						.ignorePublicAcls(true).blockPublicPolicy(true).restrictPublicBuckets(true).build())
				.build()));
		call(name, "PutBucketEncryption", () -> s3.putBucketEncryption(PutBucketEncryptionRequest.builder().bucket(name)
				.serverSideEncryptionConfiguration(ServerSideEncryptionConfiguration.builder()
						.rules(ServerSideEncryptionRule.builder()
								.applyServerSideEncryptionByDefault(ServerSideEncryptionByDefault.builder()
										.sseAlgorithm(ServerSideEncryption.AWS_KMS).kmsMasterKeyID(kmsKeyArn).build())
								.bucketKeyEnabled(false).build())
						.build())
				.build()));
		if (!corsOrigins.isEmpty()) {
			call(name, "PutBucketCors", () -> s3.putBucketCors(PutBucketCorsRequest.builder().bucket(name)
					.corsConfiguration(CORSConfiguration.builder().corsRules(CORSRule.builder().allowedOrigins(corsOrigins)
							.allowedMethods("GET", "PUT", "POST", "HEAD").allowedHeaders("*").exposeHeaders("ETag")
							.maxAgeSeconds(3000).build()).build())
					.build()));
		}
		call(name, "PutBucketLifecycleConfiguration", () -> s3.putBucketLifecycleConfiguration(
				PutBucketLifecycleConfigurationRequest.builder().bucket(name)
						.lifecycleConfiguration(BucketLifecycleConfiguration.builder().rules(LifecycleRule.builder()
								.id(ABORT_MULTIPART_RULE_ID).status(ExpirationStatus.ENABLED)
								.filter(LifecycleRuleFilter.builder().prefix("").build())
								.abortIncompleteMultipartUpload(AbortIncompleteMultipartUpload.builder()
										.daysAfterInitiation(ABORT_MULTIPART_DAYS).build())
								.build()).build())
						.build()));
		call(name, "PutBucketTagging", () -> s3.putBucketTagging(PutBucketTaggingRequest.builder().bucket(name)
				.tagging(Tagging.builder().tagSet(Tag.builder().key(TAG_PROJECT).value(projectId).build(),
						Tag.builder().key(TAG_STACK).value(stack).build()).build())
				.build()));
		String policy = policy(name, projectId);
		call(name, "PutBucketPolicy", () -> s3.putBucketPolicy(PutBucketPolicyRequest.builder().bucket(name)
				.policy(policy).build()));
	}

	private static void call(String bucket, String operation, Runnable call) {
		try {
			call.run();
		} catch (SdkException e) {
			throw new ProjectBucketException(bucket, operation, e);
		}
	}

	/** An S3 call that creates or sets up a project's bucket failed. */
	public static class ProjectBucketException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private final String bucket;
		private final String operation;

		ProjectBucketException(String bucket, String operation, SdkException cause) {
			super(operation + " on " + bucket + " failed: " + cause.getMessage(), cause);
			this.bucket = bucket;
			this.operation = operation;
		}

		public String getBucket() {
			return bucket;
		}

		public String getOperation() {
			return operation;
		}
	}
}
