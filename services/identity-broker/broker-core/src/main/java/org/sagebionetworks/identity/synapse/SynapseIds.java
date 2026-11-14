package org.sagebionetworks.identity.synapse;

import java.util.regex.Pattern;

public final class SynapseIds {

	private static final Pattern ENTITY_ID = Pattern.compile("(?i)(syn)?\\d{1,19}");

	private SynapseIds() {
	}

	/** True for {@code syn123} or {@code 123}. */
	public static boolean isEntityId(String id) {
		return id != null && ENTITY_ID.matcher(id).matches();
	}

	/** {@code syn123} and {@code 123} both give {@code 123}. */
	public static String numeric(String id) {
		if (!isEntityId(id)) {
			throw new IllegalArgumentException("Not a Synapse id: " + id);
		}
		String s = id.toLowerCase();
		return s.startsWith("syn") ? s.substring(3) : s;
	}
}
