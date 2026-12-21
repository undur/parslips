package org.objectstyle.wolips.bindings.wod;

import static org.junit.Assert.*;

import org.junit.Test;
import org.objectstyle.wolips.wodclipse.core.util.WodHtmlUtils;

/**
 * The push-back check's message and its {@code // VALID} marker.
 */
public class PushBackProblemsTest {

	@Test
	public void aValueEndingInValidIsVouchedFor() {
		assertTrue(PushBackProblems.isMarkedValid("person.fullName // VALID"));
		assertTrue(PushBackProblems.isMarkedValid("person.fullName//VALID"));
		assertTrue(PushBackProblems.isMarkedValid("person.fullName //  VALID  "));
	}

	@Test
	public void theMarkerSurvivesInAnInlineBindingsValue() {
		assertTrue(PushBackProblems.isMarkedValid(WodHtmlUtils.toBindingValue("$person.fullName // VALID", "$", "").getValue()));
	}

	@Test
	public void anUnmarkedValueIsChecked() {
		assertFalse(PushBackProblems.isMarkedValid("person.fullName"));
		assertFalse(PushBackProblems.isMarkedValid("person.VALID"));
		assertFalse("the marker must end the value", PushBackProblems.isMarkedValid("a // VALID b"));
		assertFalse(PushBackProblems.isMarkedValid(null));
	}

	@Test
	public void theMessageSaysItFailsOnlyIfTheValueChanges() {
		final String message = PushBackProblems.message("PersonCard", "name", "person.fullName");
		assertTrue(message, message.startsWith("PersonCard synchronizes its bindings: if it changes 'name', pushing it back to 'person.fullName' fails"));
		assertTrue("names the way to say it only reads", message.contains("mark the binding // VALID"));
		assertTrue("and the other ways out", message.contains("ERXNonSynchronizingComponent"));
	}
}
