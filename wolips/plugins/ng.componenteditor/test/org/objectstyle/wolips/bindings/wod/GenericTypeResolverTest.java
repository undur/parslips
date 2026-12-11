package org.objectstyle.wolips.bindings.wod;

import static org.junit.Assert.*;

import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Keypaths through generic types resolve to the type the Java compiler would see: type arguments
 * carried down any depth of superclasses and interfaces, under any type variable names, and from one
 * keypath hop to the next.
 *
 * <p>Runs against a real Java project (source types only, no JRE on its classpath: the keypath
 * machinery only needs the Java model, and the classes here don't depend on the JDK).
 */
public class GenericTypeResolverTest {

	private static JavaTestProject _project;

	private static IJavaProject _javaProject;

	@BeforeClass
	public static void createJavaProject() throws Exception {
		_project = new JavaTestProject("GenericTypeResolverTest");
		_javaProject = _project.javaProject();

		// The shape of a typical page hierarchy: the type argument is given at the bottom, the
		// accessor declared three levels up, and every level names its type variable differently.
		_project.write("ViewPage", "public abstract class ViewPage<E> { public E selectedObject() { return null; } }");
		_project.write("Middle", "public abstract class Middle<M> extends ViewPage<M> {}");
		_project.write("EditPage", "public abstract class EditPage<U> extends Middle<U> {}");
		_project.write("HasSelection", "public interface HasSelection<S> { S selection(); }");
		_project.write("Holder", "public class Holder<T> { public T value() { return null; } }");
		_project.write("Company", "public class Company { public Object title() { return null; } }");
		_project.write("Employee", "public class Employee { public Object cprnr() { return null; } public Holder<Company> employer() { return null; } }");
		_project.write("EmployeePage", """
				public abstract class EmployeePage extends EditPage<Employee> implements HasSelection<Company> {
					public Holder<Employee> holder() { return null; }
					public Holder<? extends Employee> wildcardHolder() { return null; }
					public Holder<Holder<Company>> nestedHolder() { return null; }
					public Employee[] staff() { return null; }
					public <X> X anything() { return null; }
				}""");
		// The page itself generic: nothing binds E, so it stays unknown rather than being guessed.
		_project.write("GenericPage", "public abstract class GenericPage<G> extends ViewPage<G> {}");
		_project.write("RawPage", "@SuppressWarnings(\"rawtypes\") public abstract class RawPage extends ViewPage {}");
	}

	@AfterClass
	public static void deleteProject() throws Exception {
		_project.delete();
	}

	private static BindingValueKeyPath path(String keyPath, String contextClass) throws Exception {
		return _project.path(keyPath, contextClass);
	}

	private static String lastType(String keyPath, String contextClass) throws Exception {
		final IType type = path(keyPath, contextClass).getLastType();
		return type == null ? null : type.getFullyQualifiedName('.');
	}

	@Test
	public void resolvesATypeArgumentThroughSeveralSuperclassesWithRenamedVariables() throws Exception {
		assertEquals("p.Employee", lastType("selectedObject", "EmployeePage"));
	}

	@Test
	public void keysOfTheResolvedTypeValidate() throws Exception {
		assertTrue(path("selectedObject.cprnr", "EmployeePage").isValid());
		assertFalse("a key Employee doesn't have is invalid", path("selectedObject.noSuchKey", "EmployeePage").isValid());
	}

	@Test
	public void completesOnTheResolvedType() throws Exception {
		final var proposals = path("selectedObject.cp", "EmployeePage").getPartialMatchesForLastBindingKey(false);
		assertTrue(proposals.stream().anyMatch(key -> "cprnr".equals(key.getBindingName())));
	}

	@Test
	public void resolvesATypeArgumentGivenToAnInterface() throws Exception {
		assertEquals("p.Company", lastType("selection", "EmployeePage"));
	}

	@Test
	public void carriesTypeArgumentsFromOneKeyToTheNext() throws Exception {
		assertEquals("p.Employee", lastType("holder.value", "EmployeePage"));
		assertTrue(path("holder.value.cprnr", "EmployeePage").isValid());
	}

	@Test
	public void carriesTypeArgumentsOfAMemberOfAResolvedType() throws Exception {
		assertEquals("p.Company", lastType("selectedObject.employer.value", "EmployeePage"));
	}

	@Test
	public void resolvesNestedTypeArguments() throws Exception {
		assertEquals("p.Company", lastType("nestedHolder.value.value", "EmployeePage"));
	}

	@Test
	public void readsAnUpperBoundedWildcardAsItsBound() throws Exception {
		assertEquals("p.Employee", lastType("wildcardHolder.value", "EmployeePage"));
	}

	@Test
	public void anArrayYieldsItsElementType() throws Exception {
		assertEquals("p.Employee", lastType("staff", "EmployeePage"));
	}

	@Test
	public void leavesUnboundTypeVariablesUnknown() throws Exception {
		assertNull("the page is itself generic", lastType("selectedObject", "GenericPage"));
		assertNull("the page extends a raw type", lastType("selectedObject", "RawPage"));
		assertNull("a method's own type variable", lastType("anything", "EmployeePage"));
		assertTrue("an unknown type doesn't make its keys invalid", path("selectedObject.whatever", "GenericPage").isValid());
	}

	@Test
	public void aSharedKeyResolvesPerReceiver() throws Exception {
		// "value" on Holder is one cached key, read here on Holder<Employee> and Holder<Company>.
		final TypeCache cache = new TypeCache();
		final IType page = _javaProject.findType("p.EmployeePage");
		assertEquals("p.Employee", new BindingValueKeyPath("holder.value", page, _javaProject, cache).getLastType().getFullyQualifiedName('.'));
		assertEquals("p.Company", new BindingValueKeyPath("selectedObject.employer.value", page, _javaProject, cache).getLastType().getFullyQualifiedName('.'));
		assertEquals("p.Employee", new BindingValueKeyPath("holder.value", page, _javaProject, cache).getLastType().getFullyQualifiedName('.'));
	}

	@Test
	public void theTypeBeforeTheLastKeyIsResolvedToo() throws Exception {
		assertEquals("p.Employee", path("selectedObject.cprnr", "EmployeePage").getTypeBeforeLastKey().getFullyQualifiedName('.'));
		assertEquals("p.EmployeePage", path("selectedObject", "EmployeePage").getTypeBeforeLastKey().getFullyQualifiedName('.'));
	}
}
