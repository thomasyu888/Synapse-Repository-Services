package org.sagebionetworks.identity.broker.service;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.sagebionetworks.identity.audit.AuditChain;
import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.audit.AuditEvent;
import org.sagebionetworks.identity.broker.dao.AuditDao;
import org.sagebionetworks.identity.broker.dao.Binding;
import org.sagebionetworks.identity.broker.dao.BindingDao;
import org.springframework.dao.DuplicateKeyException;

/**
 * The operator side: bindings from the snapshot import and for pipeline
 * service accounts, operator audit rows, and reading the audit chain.
 */
public class AdminService {

	static final Set<String> ADMIN_SOURCES = Set.of(Binding.SOURCE_SNAPSHOT, Binding.SOURCE_PIPELINE);
	static final Set<String> ADMIN_EVENTS = Set.of(AuditEvent.SNAPSHOT_IMPORT.name(), AuditEvent.MIGRATED.name(),
			AuditEvent.MIGRATION_INDEX.name(), AuditEvent.MIGRATION_COPY.name(), AuditEvent.MIGRATION_VERIFY.name(),
			AuditEvent.MIGRATION_REPOINT.name(), AuditEvent.MIGRATION_CUTOVER.name(),
			AuditEvent.MIGRATION_ROLLBACK.name());
	/** The project storage migration's steps, which name their project. */
	static final Set<String> PROJECT_EVENTS = Set.of(AuditEvent.MIGRATION_INDEX.name(),
			AuditEvent.MIGRATION_COPY.name(), AuditEvent.MIGRATION_VERIFY.name(), AuditEvent.MIGRATION_REPOINT.name(),
			AuditEvent.MIGRATION_CUTOVER.name(), AuditEvent.MIGRATION_ROLLBACK.name());
	static final Pattern DIGITS = Pattern.compile("\\d{1,19}");
	static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
	static final Pattern ENTITY_ID = Pattern.compile("syn\\d{1,19}");
	static final Pattern ARN = Pattern.compile("arn:[\\x21-\\x7e]{1,2044}");

	private final BindingDao bindings;
	private final AuditDao auditDao;
	private final AuditRecorder audit;
	private final Clock clock;

	public AdminService(BindingDao bindings, AuditDao auditDao, AuditRecorder audit, Clock clock) {
		this.bindings = bindings;
		this.auditDao = auditDao;
		this.audit = audit;
		this.clock = clock;
	}

	public record BindingRequest(String loginSub, String synapseUserId, String source, String snapshotSha256) {
	}

	public record BindingResult(boolean created, Binding binding) {
	}

	public BindingResult createBinding(BindingRequest r) {
		if (r == null || r.loginSub() == null || r.loginSub().isBlank() || r.loginSub().length() > 255) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "loginSub is required");
		}
		if (r.synapseUserId() == null || !DIGITS.matcher(r.synapseUserId()).matches()) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "synapseUserId must be numeric");
		}
		if (!ADMIN_SOURCES.contains(r.source())) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "source must be SNAPSHOT or PIPELINE");
		}
		if (r.snapshotSha256() != null && !SHA256.matcher(r.snapshotSha256()).matches()) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "snapshotSha256 must be lower-case hex");
		}
		Optional<Binding> bySub = bindings.findByLoginSub(r.loginSub());
		if (bySub.isPresent() && bySub.get().synapseUserId().equals(r.synapseUserId())) {
			return new BindingResult(false, bySub.get()); // re-running the import
		}
		if (bySub.isPresent() || bindings.findBySynapseUserId(r.synapseUserId()).isPresent()) {
			throw new BrokerException(409, BrokerException.ALREADY_LINKED,
					"This login or this Synapse user is already bound elsewhere");
		}
		Binding b = new Binding(r.loginSub(), r.synapseUserId(), r.source(), r.snapshotSha256(), clock.instant());
		try {
			bindings.create(b);
		} catch (DuplicateKeyException e) {
			throw new BrokerException(409, BrokerException.ALREADY_LINKED,
					"This login or this Synapse user is already bound elsewhere");
		}
		audit.record(AuditEntry.draft(AuditEvent.LINK, r.loginSub(), r.synapseUserId(), null, null, null,
				"LINKED_" + r.source(), null, null, r.snapshotSha256()));
		return new BindingResult(true, b);
	}

	/**
	 * An operator's or the login service's row. The project storage migration's rows name the project
	 * ({@code projectId}, numeric, and {@code entityId}, {@code syn{projectId}}), carry the manifest's SHA-256 in
	 * {@code snapshotSha256} and, for the copy, the migration session's ARN.
	 */
	public record AuditRequest(String event, String loginSub, String synapseUserId, String outcome,
			String snapshotSha256, String projectId, String entityId, String sessionArn) {
	}

	/** An operator or login-service row: SNAPSHOT_IMPORT, MIGRATED or a project storage migration step only. */
	public AuditEntry appendOperatorAudit(AuditRequest r) {
		if (r == null || !ADMIN_EVENTS.contains(r.event())) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST,
					"event must be SNAPSHOT_IMPORT, MIGRATED or one of " + PROJECT_EVENTS.stream().sorted().toList());
		}
		if (PROJECT_EVENTS.contains(r.event()) && r.projectId() == null) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, r.event() + " needs projectId");
		}
		if (r.projectId() != null && !DIGITS.matcher(r.projectId()).matches()) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "projectId must be numeric, without syn");
		}
		if (r.entityId() != null && !ENTITY_ID.matcher(r.entityId()).matches()) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "entityId must be a Synapse id such as syn123");
		}
		if (r.sessionArn() != null && !ARN.matcher(r.sessionArn()).matches()) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "sessionArn must be an ARN");
		}
		if (r.synapseUserId() != null && !DIGITS.matcher(r.synapseUserId()).matches()) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "synapseUserId must be numeric");
		}
		if (r.snapshotSha256() != null && !SHA256.matcher(r.snapshotSha256()).matches()) {
			throw BrokerException.badRequest(BrokerException.INVALID_REQUEST, "snapshotSha256 must be lower-case hex");
		}
		String outcome = r.outcome() == null ? null : r.outcome().substring(0, Math.min(255, r.outcome().length()));
		return audit.record(AuditEntry.draft(AuditEvent.valueOf(r.event()), r.loginSub(), r.synapseUserId(),
				r.projectId(), r.entityId(), null, outcome, null, r.sessionArn(), r.snapshotSha256()));
	}

	public record AuditView(List<AuditEntry> entries, Boolean chainValid, Long firstBadId) {
	}

	public AuditView readAudit(boolean verify) {
		List<AuditEntry> entries = auditDao.listAll();
		if (!verify) {
			return new AuditView(entries, null, null);
		}
		AuditChain.Verification v = AuditChain.verify(entries);
		return new AuditView(entries, v.valid(), v.firstBadId());
	}
}
