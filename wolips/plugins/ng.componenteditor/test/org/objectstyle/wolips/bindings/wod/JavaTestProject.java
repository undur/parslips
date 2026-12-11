package org.objectstyle.wolips.bindings.wod;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;

/**
 * A throwaway Java project in the test workspace, for tests that resolve keypaths against real
 * Java model types: a source folder with package {@code p}, and no JRE on the classpath (the
 * keypath machinery only reads the Java model, so test classes needn't compile against the JDK).
 */
final class JavaTestProject {

	private final IProject _project;

	private final IJavaProject _javaProject;

	JavaTestProject(String name) throws CoreException {
		final NullProgressMonitor monitor = new NullProgressMonitor();
		_project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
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
	}

	/** Writes {@code p/<className>.java} holding {@code body} (the class declaration). */
	void write(String className, String body) throws CoreException {
		final String source = "package p;\n\n" + body + "\n";
		_project.getFolder("src/p").getFile(className + ".java").create(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)), true, new NullProgressMonitor());
	}

	IJavaProject javaProject() {
		return _javaProject;
	}

	/** The type {@code p.<className>}; fails when it doesn't exist. */
	IType type(String className) throws CoreException {
		final IType type = _javaProject.findType("p." + className);
		if (type == null) {
			throw new IllegalStateException("p." + className + " doesn't exist");
		}
		return type;
	}

	/** Resolves {@code keyPath} against {@code p.<contextClass>} with a fresh type cache. */
	BindingValueKeyPath path(String keyPath, String contextClass) throws CoreException {
		return new BindingValueKeyPath(keyPath, type(contextClass), _javaProject, new TypeCache());
	}

	void delete() throws CoreException {
		_project.delete(true, true, new NullProgressMonitor());
	}
}
