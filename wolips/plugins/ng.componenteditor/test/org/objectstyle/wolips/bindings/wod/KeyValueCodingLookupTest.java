package org.objectstyle.wolips.bindings.wod;

import static org.junit.Assert.*;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * A key is found the way key-value coding finds it at runtime: from the key to the member names
 * it tries ({@code getK}, {@code k}, {@code isK}, {@code _getK}, {@code _k}, {@code _isK}, then the
 * fields), case-sensitively and across the whole hierarchy. A member whose name differs from the
 * key only by case doesn't hide the one KVC uses, and an acronym getter answers every key KVC maps
 * to it.
 */
public class KeyValueCodingLookupTest {

	private static JavaTestProject _project;

	@BeforeClass
	public static void createJavaProject() throws Exception {
		_project = new JavaTestProject("KeyValueCodingLookupTest");
		// A field and a getter whose names differ only by case.
		_project.write("CaseClash", """
				public class CaseClash {
					public Object aFooBar;
					public Object getAFOOBar() { return null; }
				}""");
		// The getter in a superclass, the case-clashing field in the subclass.
		_project.write("CaseClashSuper", "public class CaseClashSuper { public Object getAFOOBar() { return null; } }");
		_project.write("CaseClashSub", "public class CaseClashSub extends CaseClashSuper { public Object aFooBar; }");
		_project.write("Acronyms", """
				public class Acronyms {
					public Object getURL() { return null; }
					public Object ID() { return null; }
				}""");
		_project.write("Precedence", """
				public class Precedence {
					public Object name;
					public Object name() { return null; }
					public Object getName() { return null; }
					public Object title;
					public Object _title() { return null; }
				}""");
		_project.write("SetterOnly", "public class SetterOnly { public void setAFOOBar(Object value) { } }");
	}

	@AfterClass
	public static void deleteProject() throws Exception {
		_project.delete();
	}

	private static boolean valid(String keyPath, String contextClass) throws Exception {
		return _project.path(keyPath, contextClass).isValid();
	}

	/** The member the keypath's last key was found as. */
	private static String member(String keyPath, String contextClass) throws Exception {
		final BindingValueKeyPath path = _project.path(keyPath, contextClass);
		assertTrue(keyPath + " is valid", path.isValid());
		return path.getLastBindingKey().getBindingMember().getElementName();
	}

	@Test
	public void aMemberDifferingOnlyByCaseDoesntHideTheGetter() throws Exception {
		assertEquals("getAFOOBar", member("aFOOBar", "CaseClash"));
		assertEquals("aFooBar", member("aFooBar", "CaseClash"));
	}

	@Test
	public void aMemberDifferingOnlyByCaseInASubclassDoesntHideTheSuperclassGetter() throws Exception {
		assertEquals("getAFOOBar", member("aFOOBar", "CaseClashSub"));
	}

	@Test
	public void anAcronymGetterAnswersEveryKeyKeyValueCodingMapsToIt() throws Exception {
		assertEquals("getURL", member("URL", "Acronyms"));
		assertEquals("getURL", member("uRL", "Acronyms"));
		assertFalse("getUrl doesn't exist", valid("url", "Acronyms"));
	}

	@Test
	public void aBareCapitalizedMethodAnswersItsOwnName() throws Exception {
		assertEquals("ID", member("ID", "Acronyms"));
		assertFalse("KVC tries getID, iD, isID, _getID, _iD, _isID for iD", valid("iD", "Acronyms"));
	}

	@Test
	public void aKeyMatchingOnlyIgnoringCaseIsStillInvalid() throws Exception {
		assertFalse(valid("afoobar", "CaseClash"));
		assertFalse(valid("AFOOBAR", "CaseClash"));
	}

	@Test
	public void membersAreTriedInKeyValueCodingOrder() throws Exception {
		assertEquals("getName comes before name() and the field", "getName", member("name", "Precedence"));
		assertEquals("a method comes before a field", "_title", member("title", "Precedence"));
	}

	@Test
	public void aSetterIsFoundTheSameWay() throws Exception {
		final BindingValueKeyPath path = _project.path("aFOOBar", "SetterOnly");
		assertTrue(path.isValid());
		assertEquals("setAFOOBar", path.getLastBindingKey().getBindingMember().getElementName());
	}

	@Test
	public void theKeyKeepsTheNameItWasAskedFor() throws Exception {
		assertEquals("uRL", _project.path("uRL", "Acronyms").getLastBindingKey().getBindingName());
	}
}
