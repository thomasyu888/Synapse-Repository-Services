package org.sagebionetworks.identity.audit;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One row of the broker's audit log. {@code at} is UTC with milliseconds,
 * always in the same form, so the hash survives a database round trip.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record AuditEntry(Long id, String at, String event, String loginSub, String synapseUserId, String projectId,
		String entityId, String permission, String outcome, String code, String sessionArn, String snapshotSha256,
		String prevHash, String hash) {

	private static final DateTimeFormatter AT_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
			.withZone(ZoneOffset.UTC);

	public static String formatAt(Instant instant) {
		return AT_FORMAT.format(instant);
	}

	/** A row before it is placed in the chain: no id, prevHash or hash yet. */
	public static AuditEntry draft(AuditEvent event, String loginSub, String synapseUserId, String projectId,
			String entityId, String permission, String outcome, String code, String sessionArn, String snapshotSha256) {
		return new AuditEntry(null, null, event.name(), loginSub, synapseUserId, projectId, entityId, permission,
				outcome, code, sessionArn, snapshotSha256, null, null);
	}

	public AuditEntry withPlacement(long newId, Instant newAt, String newPrevHash) {
		return new AuditEntry(newId, formatAt(newAt), event, loginSub, synapseUserId, projectId, entityId, permission,
				outcome, code, sessionArn, snapshotSha256, newPrevHash, null);
	}

	public AuditEntry withHash(String newHash) {
		return new AuditEntry(id, at, event, loginSub, synapseUserId, projectId, entityId, permission, outcome, code,
				sessionArn, snapshotSha256, prevHash, newHash);
	}
}
