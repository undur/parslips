package ng.componenteditor.explorer;

import java.util.HashSet;
import java.util.Set;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jface.viewers.AbstractTreeViewer;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;

/**
 * Watches the workspace for resource changes that affect Parsley Explorer's
 * pulled-up source folders, and refreshes the appropriate tree-viewer node
 * when one is added, removed, moved, or has its contents change.
 *
 * <p>Two kinds of changes need handling:
 *
 * <ul>
 *   <li><b>The set of pulled-up folders changes</b> — e.g. someone creates
 *       a new {@code src/main/woresources} or any {@code components} folder
 *       under {@code src/main/resources/}, or deletes one. The project node
 *       in the tree needs to be refreshed so the new folder appears (or the
 *       deleted one disappears) at the project root level.</li>
 *   <li><b>Something is added or removed inside a pulled-up folder</b> — e.g.
 *       the user drops files into {@code src/main/components}. JDT's base
 *       content provider reacts to the resource delta on the
 *       <em>physical</em> location ({@code src/main} &gt; {@code components}),
 *       which is not the same TreeItem as the pulled-up node at the project
 *       root. So we refresh the folder it happened in ourselves.</li>
 * </ul>
 *
 * <p>Only additions and removals count. A changed file or a changed marker
 * (every save and every validation) alters nothing in the tree's structure, and
 * refreshing a folder makes the tree look inside each of its subfolders to see
 * if they're expandable: seconds on the UI thread with a few hundred components.
 *
 * <p>Lifecycle:
 * <ul>
 *   <li>Created from {@code inputChanged()} once a viewer is available.</li>
 *   <li>Disposed from {@code dispose()} — must be disposed to avoid leaking
 *       a workspace listener.</li>
 * </ul>
 *
 * <p>The listener uses {@code POST_CHANGE} so it fires after the workspace
 * commits the change. Refreshes are dispatched to the UI thread via
 * {@code Display.asyncExec} (resource change events arrive on a worker thread).
 */
class PulledUpFolderRefresher implements IResourceChangeListener {

	private final AbstractTreeViewer _viewer;

	PulledUpFolderRefresher(AbstractTreeViewer viewer) {
		_viewer = viewer;
		ResourcesPlugin.getWorkspace().addResourceChangeListener(this, IResourceChangeEvent.POST_CHANGE);
	}

	void dispose() {
		ResourcesPlugin.getWorkspace().removeResourceChangeListener(this);
	}

	@Override
	public void resourceChanged(IResourceChangeEvent event) {
		IResourceDelta delta = event.getDelta();
		if (delta == null) {
			return;
		}

		Targets targets;
		try {
			targets = targets(delta);
		}
		catch (CoreException e) {
			// Visitor cannot fail in our implementation; ignore
			return;
		}

		Set<IProject> projectsToRefresh = targets.projects();
		Set<IFolder> foldersToRefresh = targets.folders();

		if (projectsToRefresh.isEmpty() && foldersToRefresh.isEmpty()) {
			return;
		}

		// Refresh on the UI thread. The viewer's control may be disposed
		// by the time we get there (view closed), so check before refreshing.
		Display.getDefault().asyncExec(() -> {
			Control control = _viewer.getControl();
			if (control == null || control.isDisposed()) {
				return;
			}

			// Refresh project roots first (covers any pulled-up folder
			// add/remove). If a folder is inside a project whose root we're
			// refreshing anyway, no need to also refresh the folder.
			for (IProject project : projectsToRefresh) {
				IJavaProject javaProject = JavaCore.create(project);
				if (javaProject != null) {
					_viewer.refresh(javaProject);
				}
			}

			for (IFolder folder : foldersToRefresh) {
				if (projectsToRefresh.contains(folder.getProject())) {
					continue; // already refreshed via project root
				}
				_viewer.refresh(folder);
			}
		});
	}

	/**
	 * What to refresh after a change.
	 *
	 * @param projects projects whose set of pulled-up folders may have changed
	 * @param folders folders in a pulled-up folder (or the pulled-up folder itself) that
	 *            had something added to or removed from them
	 */
	record Targets(Set<IProject> projects, Set<IFolder> folders) {
	}

	/** Works out what the tree has to refresh after the given change. */
	static Targets targets(IResourceDelta delta) throws CoreException {
		Set<IProject> projects = new HashSet<>();
		Set<IFolder> folders = new HashSet<>();

		delta.accept(d -> {
			IResource resource = d.getResource();

			// Stop descending into projects that are closed or absent
			if (resource instanceof IProject project) {
				return project.isAccessible();
			}

			boolean structural = d.getKind() == IResourceDelta.ADDED || d.getKind() == IResourceDelta.REMOVED
					// A file that became a folder, or the reverse
					|| (d.getFlags() & IResourceDelta.TYPE) != 0;
			if (!structural) {
				return true;
			}

			// The set of pulled-up folders changed: the project's children are recomputed
			if (resource instanceof IFolder folder && isPulledUpCandidate(folder)) {
				projects.add(folder.getProject());
				return false;
			}

			// Something came or went inside a pulled-up folder
			if (resource.getParent() instanceof IFolder parent && isInPulledUpFolder(parent)) {
				folders.add(parent);
				return false;
			}

			// Keep descending, a pulled-up folder may be nested deeper (e.g. an ng-style
			// components/ folder under src/main/resources/)
			return true;
		});

		return new Targets(projects, folders);
	}

	/** Whether the folder is a pulled-up folder or lies within one. */
	private static boolean isInPulledUpFolder(IFolder folder) {
		for (IResource r = folder; r instanceof IFolder f; r = r.getParent()) {
			if (isPulledUpCandidate(f)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns true if this folder, by its path, would be pulled up to the
	 * project root by the Parsley Explorer content provider.
	 *
	 * <p>We can't use {@link NGPackageExplorerContentProvider#isSourceFolder}
	 * here directly because it relies on a live IFolder; on a REMOVED
	 * delta, the folder no longer exists on disk but the {@link IFolder}
	 * handle and its path are still meaningful — and the path-based check
	 * still works correctly for both added and removed folders.
	 */
	private static boolean isPulledUpCandidate(IFolder folder) {
		return NGPackageExplorerContentProvider.isSourceFolder(folder);
	}
}
