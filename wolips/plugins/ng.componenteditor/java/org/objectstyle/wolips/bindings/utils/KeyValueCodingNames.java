package org.objectstyle.wolips.bindings.utils;

import java.util.List;

/**
 * The member names key-value coding tries for a key, in the order it tries them: the reverse of
 * deriving a key from a member's name, and the only direction that's unambiguous. {@code URL} and
 * {@code uRL} both reach {@code getURL()} at runtime ("get" plus the key with its first letter
 * capitalized), so no single key derived from {@code getURL} matches every key that finds it.
 *
 * <p>Reading tries the methods {@code getKey}, {@code key}, {@code isKey}, {@code _getKey},
 * {@code _key}, {@code _isKey}, then the fields {@code _key}, {@code _isKey}, {@code key},
 * {@code isKey}. Writing tries {@code setKey} and {@code _setKey}, then the same fields. Names are
 * compared case-sensitively, as the runtime compares them.
 */
public final class KeyValueCodingNames {

	private KeyValueCodingNames() {
	}

	/**
	 * Where a member comes in key-value coding's search for {@code key}: 0 for the first name it
	 * tries, higher for later ones (methods before fields), -1 when it doesn't try this member's
	 * name for the key at all.
	 *
	 * @param key the key as written in the template
	 * @param memberName the field's or method's name
	 * @param isMethod whether the member is a method (else a field)
	 * @param forWriting whether the key is being set (setter names) rather than read
	 */
	public static int rank(String key, String memberName, boolean isMethod, boolean forWriting) {
		if (key.isEmpty()) {
			return -1;
		}
		final String capitalized = Character.toUpperCase(key.charAt(0)) + key.substring(1);
		final List<String> methods = forWriting
				? List.of("set" + capitalized, "_set" + capitalized)
				: List.of("get" + capitalized, key, "is" + capitalized, "_get" + capitalized, "_" + key, "_is" + capitalized);
		final List<String> fields = List.of("_" + key, "_is" + capitalized, key, "is" + capitalized);

		if (isMethod) {
			return methods.indexOf(memberName);
		}
		final int fieldIndex = fields.indexOf(memberName);
		return fieldIndex < 0 ? -1 : methods.size() + fieldIndex;
	}
}
