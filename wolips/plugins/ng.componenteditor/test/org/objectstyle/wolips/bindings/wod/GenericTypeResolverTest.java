package org.objectstyle.wolips.bindings.wod;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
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

	private static IProject _project;

	private static IJavaProject _javaProject;

	@BeforeClass
	public static void createJavaProject() throws Exception {
		final NullProgressMonitor monitor = new NullProgressMonitor();
		_project = ResourcesPlugin.getWorkspace().getRoot().getProject("GenericTypeResolverTest");
		if (_project.exists()) {
			_project.delete(true, true, monitor);
		}
		_project.create(monitor);
		_project.open(monitor);
		final IProjectDescription description = _project.getDescription();
		description.setNatureIds(new String[] { JavaCore.NATURE_ID });
		_project.setDescription(description, monitor);

		final IFolder src = _project.getFolder("src");
		src.create(true, true, monitor);
		src.getFolder("p").create(true, true, monitor);
		_javaProject = JavaCore.create(_project);
		_javaProject.setRawClasspath(new IClasspathEntry[] { JavaCore.newSourceEntry(src.getFullPath()) }, _project.getFullPath().append("bin"), monitor);

		// The shape of a typical page hierarchy: the type argument is given at the bottom, the
		// accessor declared three levels up, and every level names its type variable differently.
		write("ViewPage", "public abstract class ViewPage<E> { public E selectedObject() { return null; } }");
		write("Middle", "public abstract class Middle<M> extends ViewPage<M> {}");
		write("EditPage", "public abstract class EditPage<U> extends Middle<U> {}");
		write("HasSelection", "public interface HasSelection<S> { S selection(); }");
		write("Holder", "public class Holder<T> { public T value() { return null; } }");
		write("Company", "public class Company { public Object title() { return null; } }");
		write("Employee", "public class Employee { public Object cprnr() { return null; } public Holder<Company> employer() { return null; } }");
		write("EmployeePage", """
				public abstract class EmployeePage extends EditPage<Employee> implements HasSelection<Company> {
					public Holder<Employee> holder() { return null; }
					public Holder<? extends Employee> wildcardHolder() { return null; }
					public Holder<Holder<Company>> nestedHolder() { return null; }
					public Employee[] staff() { return null; }
					public <X> X anything() { return null; }
				}""");
		// The page itself generic: nothing binds E, so it stays unknown rather than being guessed.
		write("GenericPage", "public abstract class GenericPage<G> extends ViewPage<G> {}");
		write("RawPage", "@SuppressWarnings(\"rawtypes\") public abstract class RawPage extends ViewPage {}");
	}

	private static void write(String className, String body) throws Exception {
		final String source = "package p;\n\n" + body + "\n";
		_project.getFolder("src/p").getFile(className + ".java").create(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)), true, new NullProgressMonitor());
	}

	@AfterClass
	public static void deleteProject() throws Exception {
		_project.delete(true, true, new NullProgressMonitor());
	}

	private static BindingValueKeyPath path(String keyPath, String contextClass) throws Exception {
		final IType context = _javaProject.findType("p." + contextClass);
		assertNotNull("p." + contextClass + " exists", context);
		return new BindingValueKeyPath(keyPath, context, _javaProject, new TypeCache());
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
