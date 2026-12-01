package ng.componenteditor.explorer;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.util.HashSet;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * {@link PulledUpFolderRefresher}: additions and removals refresh the folder they happened in;
 * saved files and markers refresh nothing.
 */
public class PulledUpFolderRefresherTest {

	private IProject _project;
	private IFolder _components;
	private IFolder _page;
	private IFile _html;

	private final Set<IProject> _projects = new HashSet<>();
	private final Set<IFolder> _folders = new HashSet<>();

	private final IResourceChangeListener _listener = event -> {
		try {
			final PulledUpFolderRefresher.Targets targets = PulledUpFolderRefresher.targets(event.getDelta());
			_projects.addAll(targets.projects());
			_folders.addAll(targets.folders());
		}
		catch (CoreException e) {
			throw new IllegalStateException(e);
		}
	};

	@Before
	public void createProject() throws Exception {
		_project = ResourcesPlugin.getWorkspace().getRoot().getProject("PulledUpFolderRefresherTest");
		_project.create(new NullProgressMonitor());
		_project.open(new NullProgressMonitor());
		folder("src");
		folder("src/main");
		_components = folder("src/main/components");
		_page = folder("src/main/components/Page.wo");
		_html = file("src/main/components/Page.wo/Page.html");
		ResourcesPlugin.getWorkspace().addResourceChangeListener(_listener, IResourceChangeEvent.POST_CHANGE);
	}

	@After
	public void deleteProject() throws Exception {
		ResourcesPlugin.getWorkspace().removeResourceChangeListener(_listener);
		_project.delete(true, true, new NullProgressMonitor());
	}

	private IFolder folder(String path) throws Exception {
		final IFolder folder = _project.getFolder(path);
		folder.create(true, true, new NullProgressMonitor());
		return folder;
	}

	private IFile file(String path) throws Exception {
		final IFile file = _project.getFile(path);
		file.create(new ByteArrayInputStream("a".getBytes()), true, new NullProgressMonitor());
		return file;
	}

	private void assertTargets(Set<IProject> projects, Set<IFolder> folders) {
		assertEquals(projects, _projects);
		assertEquals(folders, _folders);
	}

	@Test
	public void savingAFileRefreshesNothing() throws Exception {
		_html.setContents(new ByteArrayInputStream("b".getBytes()), true, false, new NullProgressMonitor());
		assertTargets(Set.of(), Set.of());
	}

	@Test
	public void markersRefreshNothing() throws Exception {
		_html.createMarker(IMarker.PROBLEM).delete();
		_components.createMarker(IMarker.PROBLEM);
		assertTargets(Set.of(), Set.of());
	}

	@Test
	public void addingAFileRefreshesItsFolderOnly() throws Exception {
		file("src/main/components/Page.wo/Page.wod");
		assertTargets(Set.of(), Set.of(_page));
	}

	@Test
	public void removingAFileRefreshesItsFolderOnly() throws Exception {
		_html.delete(true, new NullProgressMonitor());
		assertTargets(Set.of(), Set.of(_page));
	}

	@Test
	public void addingAComponentRefreshesThePulledUpFolder() throws Exception {
		folder("src/main/components/Other.wo");
		assertTargets(Set.of(), Set.of(_components));
	}

	@Test
	public void addingOrRemovingAPulledUpFolderRefreshesTheProject() throws Exception {
		folder("src/main/woresources");
		assertTargets(Set.of(_project), Set.of());
		_projects.clear();
		_components.delete(true, new NullProgressMonitor());
		assertTargets(Set.of(_project), Set.of());
	}

	@Test
	public void ngStyleFoldersAreFoundInNewFolders() throws Exception {
		ResourcesPlugin.getWorkspace().run(monitor -> {
			try {
				folder("src/main/resources");
				folder("src/main/resources/ng");
				folder("src/main/resources/ng/components");
			}
			catch (Exception e) {
				throw new IllegalStateException(e);
			}
		}, new NullProgressMonitor());
		assertTargets(Set.of(_project), Set.of());
	}

	@Test
	public void changesOutsidePulledUpFoldersRefreshNothing() throws Exception {
		file("src/main/notes.txt");
		folder("src/other");
		assertTargets(Set.of(), Set.of());
	}
}
