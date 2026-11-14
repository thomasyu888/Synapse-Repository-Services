package org.sagebionetworks.identity.broker.service;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.audit.AuditEvent;
import org.sagebionetworks.identity.broker.aws.AssumedSession;
import org.sagebionetworks.identity.broker.aws.Permission;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager.ProjectBucket;
import org.sagebionetworks.identity.broker.aws.ProjectKeyManager;
import org.sagebionetworks.identity.broker.aws.SessionPolicyFactory;
import org.sagebionetworks.identity.broker.aws.SessionRequest;
import org.sagebionetworks.identity.broker.aws.StsSessionIssuer;
import org.sagebionetworks.identity.broker.config.BrokerConfig;
import org.sagebionetworks.identity.broker.dao.Binding;
import org.sagebionetworks.identity.broker.dao.BindingDao;
import org.sagebionetworks.identity.jwt.LoginClaims;
import org.sagebionetworks.identity.jwt.LoginTokenException;
import org.sagebionetworks.identity.jwt.LoginTokenVerifier;
import org.sagebionetworks.identity.synapse.EntityPermissions;
import org.sagebionetworks.identity.synapse.PathEntry;
import org.sagebionetworks.identity.synapse.SynapseClient;
import org.sagebionetworks.identity.synapse.SynapseClientException;
import org.sagebionetworks.identity.synapse.SynapseIds;
import org.sagebionetworks.identity.synapse.SynapseUserProfile;
import org.sagebionetworks.identity.synapse.UploadDestination;
import org.springframework.dao.DuplicateKeyException;

/**
 * POST /credentials and POST /link: the broker's checks, in the contract's
 * order. Every Synapse call uses the user's own Synapse token; the login
 * token decides who the user is, through the broker's own binding table.
 * <p>
 * Sessions go to the project's own bucket, which the broker names from its
 * template and creates on first use, never to a bucket Synapse names; or to
 * a partner's bucket on the broker's allow-list, with the partner's role and
 * key. Every failed upstream call (Synapse, KMS, S3, STS) is logged with what
 * failed, and the refusal's reason says which.
 */
public class CredentialService {

	private static final Logger LOG = System.getLogger(CredentialService.class.getName());

	private final BrokerConfig config;
	private final LoginTokenVerifier loginTokens;
	private final BindingDao bindings;
	private final SynapseClient synapse;
	private final ProjectKeyManager keys;
	private final ProjectBucketManager buckets;
	private final StsSessionIssuer sessions;
	private final AuditRecorder audit;
	private final Clock clock;

	public CredentialService(BrokerConfig config, LoginTokenVerifier loginTokens, BindingDao bindings,
			SynapseClient synapse, ProjectKeyManager keys, ProjectBucketManager buckets, StsSessionIssuer sessions,
			AuditRecorder audit, Clock clock) {
		this.config = config;
		this.loginTokens = loginTokens;
		this.bindings = bindings;
		this.synapse = synapse;
		this.keys = keys;
		this.buckets = buckets;
		this.sessions = sessions;
		this.audit = audit;
		this.clock = clock;
	}

	/** What is known so far about a request, for its audit row. */
	private static final class Ctx {
		String loginSub;
		String userId;
		String projectId;
		String entityId;
		String permission;
	}

	public CredentialResponse issueCredentials(String authorization, String synapseAuthorization,
			CredentialRequest request) {
		Ctx ctx = new Ctx();
		if (request != null) {
			ctx.entityId = request.entityId();
			ctx.permission = request.permission();
		}
		try {
			return issue(ctx, authorization, synapseAuthorization, request);
		} catch (LoginTokenException e) {
			audit.recordDenial(e.getSubject(), null, null, ctx.entityId, ctx.permission, e.getCode());
			throw e;
		} catch (BrokerException e) {
			if (!BrokerException.AUDIT_FAILED.equals(e.getCode())) {
				audit.recordDenial(ctx.loginSub, ctx.userId, ctx.projectId, ctx.entityId, ctx.permission, e.getCode());
			}
			throw e;
		}
	}

	private CredentialResponse issue(Ctx ctx, String authorization, String synapseAuthorization,
			CredentialRequest request) {
		// 1. Login token: RS256/JWKS, iss, aud, azp, exp, email_verified.
		LoginClaims login = loginTokens.verifyAuthorizationHeader(authorization);
		ctx.loginSub = login.subject();

		if (request == null || !SynapseIds.isEntityId(request.entityId())) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "entityId must be a Synapse id such as syn123");
		}
		Permission permission = Permission.fromWire(request.permission());
		if (permission == null) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "permission must be read_only or read_write");
		}
		String entityId = "syn" + SynapseIds.numeric(request.entityId());
		ctx.entityId = entityId;

		// 2. Binding: the broker's own table, never a token claim.
		String userId = boundUser(login.subject());
		ctx.userId = userId;

		// 3. The Synapse token belongs to that user.
		String synapseToken = synapseToken(synapseAuthorization);
		requireOwner(synapseToken, userId);

		// 4. Project: the first entry after root.
		List<PathEntry> path = synapseCall(() -> synapse.getEntityPath(synapseToken, entityId));
		if (path.size() < 2) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, entityId + " is not inside a project");
		}
		String projectId = path.get(1).numericId();
		ctx.projectId = projectId;

		// 5. Permission, as Synapse answers it for the user.
		EntityPermissions perms = synapseCall(() -> synapse.getEntityPermissions(synapseToken, entityId));
		boolean allowed = permission == Permission.READ_ONLY ? perms.canDownload() : perms.canUpload();
		if (!allowed) {
			throw BrokerException.forbidden(BrokerException.PERMISSION_DENIED, "Synapse does not allow "
					+ (permission == Permission.READ_ONLY ? "download from " : "upload to ") + entityId);
		}

		// 6. Storage location of the container (the entity, or a file's parent).
		PathEntry self = path.get(path.size() - 1);
		String containerId = self.isContainer() ? self.id() : path.get(path.size() - 2).id();
		UploadDestination dest = synapseCall(() -> synapse.getDefaultUploadDestination(synapseToken, containerId));
		Target target = target(dest, projectId);

		// 7. KMS key: the project's own, unless a partner brings theirs.
		String kmsKeyArn = target.kmsKeyArn;
		if (kmsKeyArn == null) {
			try {
				kmsKeyArn = keys.getOrCreateProjectKey(projectId);
			} catch (RuntimeException e) {
				LOG.log(Level.ERROR, "KMS key for project " + projectId + " failed: " + e.getMessage(), e);
				throw new BrokerException(502, BrokerException.UPSTREAM_UNAVAILABLE,
						"AWS KMS refused or failed for the key of project " + projectId);
			}
		}

		// 7b. The project's bucket, created on first use with the project's key as its default encryption.
		if (target.projectBucket) {
			ensureProjectBucket(ctx, login.subject(), projectId, kmsKeyArn);
		}

		// 8. Session.
		String readPrefix = target.readPrefix;
		String writePrefix = permission == Permission.READ_WRITE ? readPrefix + userId + "/" : null;
		String policy = SessionPolicyFactory.build(target.bucket, readPrefix, writePrefix, kmsKeyArn, permission);
		SessionRequest sessionRequest = new SessionRequest(target.roleArn, target.externalId, userId, projectId,
				login.subject(), policy, config.sessionDurationSeconds());
		String loginSubFallback = sessionRequest.loginSubFallback();
		if (loginSubFallback != null) {
			// AWS's records then name the user only through the session's userId; the audit row keeps the loginSub.
			LOG.log(Level.WARNING, "Session " + sessionRequest.roleSessionName() + ": " + loginSubFallback
					+ " (the loginSub is too long or has characters STS refuses)");
		}
		AssumedSession session;
		try {
			session = sessions.assume(sessionRequest);
		} catch (RuntimeException e) {
			LOG.log(Level.ERROR, "AssumeRole on " + target.roleArn + " for " + sessionRequest.roleSessionName()
					+ " failed: " + e.getMessage(), e);
			throw new BrokerException(502, BrokerException.UPSTREAM_UNAVAILABLE, "AWS STS refused or failed");
		}

		// 9. Audit, before the credentials leave. Its code says when the session's name or tags lack the loginSub.
		audit.record(AuditEntry.draft(AuditEvent.CREDENTIALS, login.subject(), userId, projectId, entityId,
				permission.wire(), "ALLOWED", loginSubFallback, session.sessionArn(), null));

		return new CredentialResponse(session.accessKeyId(), session.secretAccessKey(), session.sessionToken(),
				session.expiration().toString(), config.region(), config.s3PublicEndpoint(), target.bucket,
				target.baseKey, projectId, userId, readPrefix, writePrefix, kmsKeyArn, "synapse-" + userId,
				session.sessionArn());
	}

	/**
	 * Where a session goes: the bucket, the role, external id and key, and the prefix the session reads under (the
	 * user writes under {@code readPrefix + userId/}). {@code projectBucket} is the project's own bucket, which the
	 * broker creates.
	 */
	private record Target(String bucket, boolean projectBucket, String baseKey, String readPrefix, String roleArn,
			String externalId, String kmsKeyArn) {
	}

	Target target(UploadDestination dest, String projectId) {
		if (dest == null || !dest.isUserSigned()) {
			throw BrokerException.badRequest(BrokerException.NOT_USER_SIGNED_STORAGE,
					"The container's storage is not a UserSignedS3UploadDestination");
		}
		String projectBucket = buckets.bucketName(projectId);
		if (projectBucket.equals(dest.bucket())) {
			// The project is the bucket: objects go under {userId}/, with Sage's role and the project's key.
			if (isPartnerRole(dest.roleArn()) || !isBlank(dest.externalId()) || !isBlank(dest.kmsKeyArn())) {
				throw BrokerException.badRequest(BrokerException.NOT_USER_SIGNED_STORAGE,
						"Project " + projectId + "'s own bucket takes no partner roleArn, externalId or kmsKeyArn");
			}
			return new Target(projectBucket, true, "", "", config.userDataRoleArn(), null, null);
		}
		if (dest.bucket() == null || !config.allowedBuckets().contains(dest.bucket())) {
			throw BrokerException.badRequest(BrokerException.NOT_USER_SIGNED_STORAGE, "Bucket " + dest.bucket()
					+ " is neither project " + projectId + "'s own bucket (" + projectBucket
					+ ") nor a partner bucket on the broker's allow-list");
		}
		// A partner's bucket holds many projects: {baseKey/}{projectId}/{userId}/, with the partner's role and key.
		if (!isPartnerRole(dest.roleArn()) || !config.allowedRoleArns().contains(dest.roleArn())) {
			throw BrokerException.badRequest(BrokerException.NOT_USER_SIGNED_STORAGE, "Partner bucket " + dest.bucket()
					+ " needs a partner role on the broker's allow-list, not " + dest.roleArn());
		}
		if (isBlank(dest.kmsKeyArn())) {
			throw BrokerException.badRequest(BrokerException.NOT_USER_SIGNED_STORAGE,
					"Partner storage must name its kmsKeyArn");
		}
		return new Target(dest.bucket(), false, dest.baseKey() == null ? "" : dest.baseKey(),
				SessionPolicyFactory.readPrefix(dest.baseKey(), projectId), dest.roleArn(),
				blankToNull(dest.externalId()), dest.kmsKeyArn());
	}

	private boolean isPartnerRole(String roleArn) {
		return !isBlank(roleArn) && !roleArn.equals(config.userDataRoleArn());
	}

	private void ensureProjectBucket(Ctx ctx, String loginSub, String projectId, String kmsKeyArn) {
		ProjectBucket bucket;
		try {
			bucket = buckets.ensureProjectBucket(projectId, kmsKeyArn);
		} catch (RuntimeException e) {
			LOG.log(Level.ERROR, "Bucket for project " + projectId + " failed: " + e.getMessage(), e);
			throw new BrokerException(502, BrokerException.UPSTREAM_UNAVAILABLE,
					"AWS S3 refused or failed to set up the bucket of project " + projectId + ": " + e.getMessage());
		}
		if (bucket.created()) {
			// The bucket exists whatever happens next, so its row must not fail the request.
			audit.recordQuietly(AuditEntry.draft(AuditEvent.BUCKET_CREATED, loginSub, ctx.userId, projectId,
					ctx.entityId, ctx.permission, "CREATED s3://" + bucket.name(), null, null, null));
		}
	}

	public LinkResponse link(String authorization, String synapseAuthorization) {
		Ctx ctx = new Ctx();
		try {
			LoginClaims login = loginTokens.verifyAuthorizationHeader(authorization);
			ctx.loginSub = login.subject();
			String synapseToken = synapseToken(synapseAuthorization);
			SynapseUserProfile profile = profile(synapseToken);
			ctx.userId = profile.ownerId();
			if (bindings.findByLoginSub(login.subject()).isPresent()
					|| bindings.findBySynapseUserId(profile.ownerId()).isPresent()) {
				throw new BrokerException(409, BrokerException.ALREADY_LINKED,
						"This login or this Synapse user is already linked");
			}
			try {
				bindings.create(new Binding(login.subject(), profile.ownerId(), Binding.SOURCE_LINK, null, clock.instant()));
			} catch (DuplicateKeyException e) {
				throw new BrokerException(409, BrokerException.ALREADY_LINKED,
						"This login or this Synapse user is already linked");
			}
			audit.record(AuditEntry.draft(AuditEvent.LINK, login.subject(), profile.ownerId(), null, null, null,
					"LINKED_" + Binding.SOURCE_LINK, null, null, null));
			return new LinkResponse(login.subject(), profile.ownerId(), Binding.SOURCE_LINK);
		} catch (LoginTokenException e) {
			audit.recordDenial(e.getSubject(), null, null, null, null, e.getCode());
			throw e;
		} catch (BrokerException e) {
			if (!BrokerException.AUDIT_FAILED.equals(e.getCode())) {
				audit.recordDenial(ctx.loginSub, ctx.userId, null, null, null, e.getCode());
			}
			throw e;
		}
	}

	private String boundUser(String loginSub) {
		Optional<Binding> b = bindings.findByLoginSub(loginSub);
		if (b.isEmpty()) {
			throw BrokerException.forbidden(BrokerException.NOT_LINKED,
					"This login is not linked to a Synapse account");
		}
		return b.get().synapseUserId();
	}

	static String synapseToken(String synapseAuthorization) {
		String t = LoginTokenVerifier.bearer(synapseAuthorization);
		if (t == null) {
			throw BrokerException.forbidden(BrokerException.SYNAPSE_USER_MISMATCH,
					"X-Synapse-Authorization: Bearer <Synapse access token> is required");
		}
		return t;
	}

	private SynapseUserProfile profile(String synapseToken) {
		try {
			SynapseUserProfile p = synapse.getMyUserProfile(synapseToken);
			if (p == null || p.ownerId() == null) {
				throw BrokerException.forbidden(BrokerException.SYNAPSE_USER_MISMATCH, "Synapse returned no profile");
			}
			return p;
		} catch (SynapseClientException e) {
			String what = logUpstreamFailure(e);
			if (e.isUnavailable()) {
				throw new BrokerException(502, BrokerException.UPSTREAM_UNAVAILABLE, what);
			}
			throw BrokerException.forbidden(BrokerException.SYNAPSE_USER_MISMATCH,
					"Synapse refused the Synapse token (" + what + ")");
		}
	}

	private void requireOwner(String synapseToken, String userId) {
		if (!userId.equals(profile(synapseToken).ownerId())) {
			throw BrokerException.forbidden(BrokerException.SYNAPSE_USER_MISMATCH,
					"The Synapse token belongs to another user than this login");
		}
	}

	private interface SynapseCall<T> {
		T run();
	}

	private static <T> T synapseCall(SynapseCall<T> call) {
		try {
			return call.run();
		} catch (SynapseClientException e) {
			String what = logUpstreamFailure(e);
			if (e.isUnavailable()) {
				throw new BrokerException(502, BrokerException.UPSTREAM_UNAVAILABLE, what);
			}
			if (e.getStatus() == 404) {
				throw new BrokerException(404, BrokerException.NOT_FOUND, what);
			}
			if (e.getStatus() == 401 || e.getStatus() == 403) {
				throw BrokerException.forbidden(BrokerException.PERMISSION_DENIED, what);
			}
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, what);
		}
	}

	/**
	 * Logs a failed Synapse call: which call, its status or exception, and how long it took (never a token).
	 * Synapse being down or slow is a WARNING; a refusal, which Synapse decides, is INFO.
	 *
	 * @return the same description, for the refusal's reason
	 */
	static String logUpstreamFailure(SynapseClientException e) {
		String what = e.describe();
		LOG.log(e.isUnavailable() ? Level.WARNING : Level.INFO, "Upstream failure: {0}", what);
		return what;
	}

	private static String blankToNull(String s) {
		return isBlank(s) ? null : s;
	}

	private static boolean isBlank(String s) {
		return s == null || s.isBlank();
	}
}
