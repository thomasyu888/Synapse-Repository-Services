package org.sagebionetworks.identity.cli;

import java.util.HashMap;
import java.util.Map;

/** {@code --name value} pairs. */
final class Args {

	private final Map<String, String> values = new HashMap<>();

	Args(String[] argv) {
		for (int i = 0; i < argv.length; i++) {
			String a = argv[i];
			if (!a.startsWith("--")) {
				throw new IllegalArgumentException("Unexpected argument " + a);
			}
			String name = a.substring(2);
			int eq = name.indexOf('=');
			if (eq >= 0) {
				values.put(name.substring(0, eq), name.substring(eq + 1));
			} else if (i + 1 < argv.length && !argv[i + 1].startsWith("--")) {
				values.put(name, argv[++i]);
			} else {
				values.put(name, "true");
			}
		}
	}

	String required(String name) {
		String v = values.get(name);
		if (v == null || v.isBlank()) {
			throw new IllegalArgumentException("Missing --" + name);
		}
		return v;
	}

	String get(String name, String defaultValue) {
		String v = values.get(name);
		if (v == null) {
			v = System.getenv(name.toUpperCase().replace('-', '_'));
		}
		return v == null ? defaultValue : v;
	}
}
