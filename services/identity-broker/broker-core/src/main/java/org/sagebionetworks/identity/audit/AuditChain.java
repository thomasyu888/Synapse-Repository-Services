package org.sagebionetworks.identity.audit;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * The audit hash chain: {@code hash = sha256hex(prevHash + "\n" + canonical)},
 * where {@code canonical} is the row without {@code hash} as JSON with keys
 * sorted, no whitespace, nulls kept and non-ASCII written as JSON unicode escapes.
 * For ASCII rows (all the broker writes: ids, codes, ARNs) that is exactly
 * Python's {@code json.dumps(row, sort_keys=True, separators=(",", ":"))}, so
 * anyone can re-check the chain. The first row's prevHash is 64 zeros.
 */
public final class AuditChain {

	public static final String GENESIS = "0".repeat(64);

	private static final ObjectMapper CANONICAL = JsonMapper.builder()
			.enable(JsonWriteFeature.ESCAPE_NON_ASCII)
			.build();

	private AuditChain() {
	}

	public static String canonicalJson(AuditEntry e) {
		Map<String, Object> m = new TreeMap<>();
		m.put("id", e.id());
		m.put("at", e.at());
		m.put("event", e.event());
		m.put("loginSub", e.loginSub());
		m.put("synapseUserId", e.synapseUserId());
		m.put("projectId", e.projectId());
		m.put("entityId", e.entityId());
		m.put("permission", e.permission());
		m.put("outcome", e.outcome());
		m.put("code", e.code());
		m.put("sessionArn", e.sessionArn());
		m.put("snapshotSha256", e.snapshotSha256());
		m.put("prevHash", e.prevHash());
		try {
			return CANONICAL.writeValueAsString(m);
		} catch (JsonProcessingException ex) {
			throw new IllegalStateException(ex);
		}
	}

	public static String computeHash(AuditEntry e) {
		return sha256Hex(e.prevHash() + "\n" + canonicalJson(e));
	}

	/**
	 * Place a draft after {@code previous} (null for the first row) and hash it.
	 */
	public static AuditEntry seal(AuditEntry draft, AuditEntry previous, Instant now) {
		long id = previous == null ? 1L : previous.id() + 1L;
		String prevHash = previous == null ? GENESIS : previous.hash();
		AuditEntry placed = draft.withPlacement(id, now, prevHash);
		return placed.withHash(computeHash(placed));
	}

	/** The result of checking a chain: valid, or the id of the first bad row. */
	public record Verification(boolean valid, Long firstBadId, String problem) {
		static Verification ok() {
			return new Verification(true, null, null);
		}
	}

	/**
	 * Check a complete chain, ordered by id from the first row. Any edited,
	 * removed, inserted or reordered row breaks it.
	 */
	public static Verification verify(List<AuditEntry> entries) {
		String expectedPrev = GENESIS;
		Long expectedId = null;
		for (AuditEntry e : entries) {
			if (expectedId != null && (e.id() == null || e.id() != expectedId + 1)) {
				return new Verification(false, e.id(), "id does not follow " + expectedId);
			}
			if (!expectedPrev.equals(e.prevHash())) {
				return new Verification(false, e.id(), "prevHash does not match the previous row's hash");
			}
			if (!computeHash(e).equals(e.hash())) {
				return new Verification(false, e.id(), "hash does not match the row's content");
			}
			expectedPrev = e.hash();
			expectedId = e.id();
		}
		return Verification.ok();
	}

	public static String sha256Hex(String s) {
		try {
			return HexFormat.of()
					.formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
