package org.objectstyle.wolips.bindings.wod;

import java.util.regex.Pattern;

/**
 * The texts and rules of the push-back check in {@link AbstractWodElement}: a synchronizing
 * component bound to a keypath that can't be set. Kept apart so they can be tested without a
 * Java project.
 */
final class PushBackProblems {

	/**
	 * A binding value the developer vouched for: ends with {@code // VALID}, as an inline binding
	 * writes it (a WOD file's {@code // VALID} comment arrives as {@link IWodBinding#shouldValidate()}).
	 * The same marker {@link BindingValueKeyPath} accepts.
	 */
	private static final Pattern MARKED_VALID = Pattern.compile(".*//\\s*VALID\\s*$", Pattern.DOTALL);

	private PushBackProblems() {
	}

	/** Whether the binding value carries the {@code // VALID} marker. */
	static boolean isMarkedValid(String value) {
		return value != null && MARKED_VALID.matcher(value).matches();
	}

	/**
	 * The problem's message: what fails and when (only if the component changes the value, since
	 * an unchanged value isn't pushed), and the ways out.
	 */
	static String message(String componentName, String bindingName, String value) {
		return componentName + " synchronizes its bindings: if it changes '" + bindingName + "', pushing it back to '" + value
				+ "' fails, as that can't be set (no setter or field). Fine if " + componentName + " only reads it (mark the binding // VALID to say so);"
				+ " otherwise bind a settable key, or make " + componentName + " non-synchronizing (extend ERXNonSynchronizingComponent,"
				+ " or return false from synchronizesVariablesWithBindings())";
	}
}
