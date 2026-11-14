package org.sagebionetworks.identity.broker.service;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.audit.AuditEvent;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager.ProjectBucket;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager.ProjectBucketException;
import org.sagebionetworks.identity.broker.aws.ProjectKeyManager;
import org.sagebionetworks.identity.broker.config.BrokerConfig;
import org.sagebionetworks.identity.broker.dao.MigrationWindowDao;

/**
 * A project's migration window: while it is open, the project's bucket policy and key policy admit the migration
 * principal (the broker's {@code BROKER_MIGRATION_PRINCIPAL_ARN_PATTERNS}, with its SourceIdentity), so that it can copy
 * the project's legacy files in and read them back. Never the backend, never the broker itself, and never a principal
 * a request names. Opening creates the project's key and bucket when missing, as the first credentials would.
 * <p>
 * The window is a row in the broker's own database, so a policy the broker writes for any other reason (its first
 * credentials after a restart) keeps it. Opening and closing each write a {@code MIGRATION_WINDOW} audit row.
 */
public class MigrationWindowService {

	private static final Logger LOG = System.getLogger(MigrationWindowService.class.getName());
	private static final Pattern DIGITS = Pattern.compile("\\d{1,19}");

	private final MigrationWindowDao windows;
	private final ProjectKeyManager keys;
	private final ProjectBucketManager buckets;
	private final AuditRecorder audit;
	private final BrokerConfig config;
	private final Clock clock;

	public MigrationWindowService(MigrationWindowDao windows, ProjectKeyManager keys, ProjectBucketManager buckets,
			AuditRecorder audit, BrokerConfig config, Clock clock) {
		this.windows = windows;
		this.keys = keys;
		this.buckets = buckets;
		this.audit = audit;
		this.config = config;
		this.clock = clock;
	}

	/**
	 * The window of a project: its bucket and key (null before either exists), whether it is open and since when, and
	 * the principal it admits.
	 */
	public record WindowView(String projectId, String bucket, String kmsKeyArn, boolean open, String openedOn,
			List<String> principalArnPatterns, String sourceIdentity) {
	}

	public WindowView open(String projectId) {
		validate(projectId);
		// Recorded first: the policies written next read the window from the table.
		boolean opened = windows.open(projectId, clock.instant());
		String keyArn;
		ProjectBucket bucket;
		try {
			keyArn = keys.applyKeyPolicy(projectId);
			bucket = buckets.ensureProjectBucket(projectId, keyArn);
			// A bucket this process set up before the window opened has the policy without it.
			buckets.applyPolicy(projectId);
		} catch (RuntimeException e) {
			LOG.log(Level.ERROR, "Opening the migration window of project " + projectId + " failed: " + e.getMessage(), e);
			if (opened) {
				windows.close(projectId);
				restorePoliciesQuietly(projectId);
			}
			throw new BrokerException(502, BrokerException.UPSTREAM_UNAVAILABLE,
					"AWS refused or failed to open project " + projectId + "'s bucket and key to the migration principal: "
							+ e.getMessage());
		}
		if (bucket.created()) {
			audit.recordQuietly(AuditEntry.draft(AuditEvent.BUCKET_CREATED, null, null, projectId, "syn" + projectId,
					null, "CREATED s3://" + bucket.name(), null, null, null));
		}
		if (opened) {
			audit.record(AuditEntry.draft(AuditEvent.MIGRATION_WINDOW, null, null, projectId, "syn" + projectId, null,
					"OPENED s3://" + bucket.name(), null, null, null));
		}
		return view(projectId, keyArn);
	}

	/**
	 * Closes the window and writes the project's policies again without the migration principal. Closing a closed
	 * window writes them again too (so a close that failed half-way can be repeated), and no audit row.
	 */
	public WindowView close(String projectId) {
		validate(projectId);
		boolean closed = windows.close(projectId);
		Optional<String> keyArn = keys.findProjectKey(projectId);
		if (keyArn.isPresent()) {
			try {
				keys.applyKeyPolicy(projectId);
				applyBucketPolicyIfBucketExists(projectId);
			} catch (RuntimeException e) {
				LOG.log(Level.ERROR, "Closing the migration window of project " + projectId + " failed: " + e.getMessage(), e);
				throw new BrokerException(502, BrokerException.UPSTREAM_UNAVAILABLE, "AWS refused or failed to write project "
						+ projectId + "'s policies without the migration principal: " + e.getMessage()
						+ "; the window is closed in the broker: repeat the call");
			}
		}
		if (closed) {
			audit.record(AuditEntry.draft(AuditEvent.MIGRATION_WINDOW, null, null, projectId, "syn" + projectId, null,
					"CLOSED s3://" + buckets.bucketName(projectId), null, null, null));
		}
		return view(projectId, keyArn.orElse(null));
	}

	public WindowView get(String projectId) {
		validate(projectId);
		return view(projectId, keys.findProjectKey(projectId).orElse(null));
	}

	private WindowView view(String projectId, String keyArn) {
		Optional<String> openedOn = windows.openedOn(projectId).map(AuditEntry::formatAt);
		return new WindowView(projectId, buckets.bucketName(projectId), keyArn, openedOn.isPresent(),
				openedOn.orElse(null), config.migrationPrincipalArnPatterns(), config.migrationSourceIdentity());
	}

	private void applyBucketPolicyIfBucketExists(String projectId) {
		try {
			buckets.applyPolicy(projectId);
		} catch (ProjectBucketException e) {
			if (!isNoSuchBucket(e)) {
				throw e;
			}
		}
	}

	private static boolean isNoSuchBucket(ProjectBucketException e) {
		return e.getCause() instanceof software.amazon.awssdk.services.s3.model.S3Exception s3
				&& (s3.statusCode() == 404 || "NoSuchBucket".equals(s3.awsErrorDetails() == null ? null
						: s3.awsErrorDetails().errorCode()));
	}

	private void restorePoliciesQuietly(String projectId) {
		try {
			if (keys.findProjectKey(projectId).isPresent()) {
				keys.applyKeyPolicy(projectId);
				applyBucketPolicyIfBucketExists(projectId);
			}
		} catch (RuntimeException e) {
			LOG.log(Level.ERROR, "Could not put project " + projectId + "'s policies back after a failed open: "
					+ e.getMessage(), e);
		}
	}

	private static void validate(String projectId) {
		if (projectId == null || !DIGITS.matcher(projectId).matches()) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST,
					"projectId must be the project's numeric id, without syn");
		}
	}
}
