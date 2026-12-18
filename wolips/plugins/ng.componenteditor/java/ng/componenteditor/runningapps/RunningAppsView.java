package ng.componenteditor.runningapps;

import java.net.URL;
import java.util.List;
import java.util.function.Function;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchesListener2;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.debug.ui.DebugUITools;
import org.eclipse.debug.ui.IDebugUIConstants;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.JFacePreferences;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.resource.LocalResourceManager;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.ColumnViewerToolTipSupport;
import org.eclipse.jface.viewers.IElementComparer;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.console.ConsolePlugin;
import org.eclipse.ui.console.IConsole;
import org.eclipse.ui.console.IConsoleConstants;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.objectstyle.wolips.componenteditor.ComponenteditorPlugin;
import org.objectstyle.wolips.devserver.RunningApps;

/**
 * The Running Apps view: every application running in (or registered with) this Eclipse, with
 * its port, runtime, state, uptime, who started it (you or an agent) and when an agent last
 * worked on it, plus actions to open it in a browser, show its console, restart or stop it and
 * edit its launch configuration. Each row's icon is its launch mode, run or debug, as Eclipse's
 * own launch buttons draw them.
 *
 * <p>Below the running apps comes the history: the latest finished run of each configuration,
 * greyed out, most recently stopped first, so a recently stopped app is one Launch away.
 *
 * <p>The data is {@link RunningApps#snapshot()}, the same facts the dev server gives agents. A
 * snapshot probes ports, so it's taken in a background job, every {@link #POLL_MILLIS} while the
 * view is open and right away when a launch starts or ends; the table is updated on the UI thread.
 * Restart and Stop also run in jobs, because they wait for processes.
 *
 * <p>Rows are matched by app (configuration, or registered name outside Eclipse), not by value, so
 * the selection survives the refreshes even though every snapshot makes new records.
 */
public class RunningAppsView extends ViewPart {

	public static final String ID = "ng.componenteditor.runningapps.RunningAppsView";

	/** How often the view re-reads the apps while open: often enough that uptimes and agent activity stay current. */
	static final long POLL_MILLIS = 3000;

	private TableViewer _viewer;

	private RefreshJob _refreshJob;

	private ILaunchesListener2 _launchListener;

	private Action _openInBrowser;

	private Action _showConsole;

	private Action _restart;

	private Action _stop;

	private Action _stopAll;

	/** The rows last shown, for Stop All; replaced on every refresh. */
	private List<RunningApps.App> _apps = List.of();

	private Action _refresh;

	private Action _editConfiguration;

	private Action _clearHistory;

	/** Owns the greyed-out mode icons made for the history rows; disposed with the view. */
	private LocalResourceManager _resources;

	@Override
	public void createPartControl(Composite parent) {
		_viewer = new TableViewer(parent, SWT.SINGLE | SWT.FULL_SELECTION | SWT.H_SCROLL | SWT.V_SCROLL);
		_viewer.getTable().setHeaderVisible(true);
		_viewer.getTable().setLinesVisible(true);
		_viewer.setContentProvider(ArrayContentProvider.getInstance());
		_viewer.setComparer(new AppComparer());
		_resources = new LocalResourceManager(JFaceResources.getResources(), _viewer.getControl());
		// The App column's tooltip names the launch mode its icon shows.
		ColumnViewerToolTipSupport.enableFor(_viewer);

		column("App", 180, app -> app.name());
		column("Port", 60, app -> app.port() == null ? "" : String.valueOf(app.port()));
		column("Runtime", 95, app -> RunningAppsLabels.runtime(app.runtime()));
		column("Status", 130, app -> RunningAppsLabels.status(app, System.currentTimeMillis()));
		column("Up for", 90, app -> RunningAppsLabels.elapsed(app.startedMillis(), System.currentTimeMillis()));
		column("Started by", 105, app -> RunningAppsLabels.origin(app.origin()));
		column("Agent activity", 110, app -> RunningAppsLabels.agentActivity(app.agentTouchedMillis(), System.currentTimeMillis()));
		column("Launch config", 200, app -> app.configName() == null ? "" : app.configName());

		createActions();
		contributeActions();
		_viewer.addSelectionChangedListener(event -> updateActions());
		_viewer.addDoubleClickListener(event -> _openInBrowser.run());
		updateActions();

		_refreshJob = new RefreshJob();
		_refreshJob.schedule();

		// A launch starting or ending shows at once, not at the next poll.
		_launchListener = new ILaunchesListener2() {
			@Override
			public void launchesTerminated(ILaunch[] launches) {
				refreshSoon();
			}

			@Override
			public void launchesAdded(ILaunch[] launches) {
				refreshSoon();
			}

			@Override
			public void launchesRemoved(ILaunch[] launches) {
				refreshSoon();
			}

			@Override
			public void launchesChanged(ILaunch[] launches) {
				// Changes within a launch (a process added) don't change the row.
			}
		};
		DebugPlugin.getDefault().getLaunchManager().addLaunchListener(_launchListener);
	}

	/**
	 * Adds a column. Every column greys out the history rows; the first also shows the launch
	 * mode's icon, with the mode as its tooltip.
	 */
	private void column(String title, int width, Function<RunningApps.App, String> text) {
		final boolean first = _viewer.getTable().getColumnCount() == 0;
		final TableViewerColumn column = new TableViewerColumn(_viewer, SWT.NONE);
		column.getColumn().setText(title);
		column.getColumn().setWidth(width);
		column.setLabelProvider(new ColumnLabelProvider() {
			@Override
			public String getText(Object element) {
				return text.apply((RunningApps.App) element);
			}

			@Override
			public Color getForeground(Object element) {
				// The qualifier color is the theme's grey for secondary text (as in "- Java Application").
				return ((RunningApps.App) element).running() ? null : JFaceResources.getColorRegistry().get(JFacePreferences.QUALIFIER_COLOR);
			}

			@Override
			public Image getImage(Object element) {
				return first ? modeImage((RunningApps.App) element) : null;
			}

			@Override
			public String getToolTipText(Object element) {
				final String mode = RunningAppsLabels.mode(((RunningApps.App) element).mode());
				return first && !mode.isEmpty() ? mode : null;
			}
		});
	}

	/** Eclipse's run or debug icon for the app's launch mode, greyed out for the history; none outside Eclipse. */
	private Image modeImage(RunningApps.App app) {
		final String key = "debug".equals(app.mode()) ? IDebugUIConstants.IMG_ACT_DEBUG : "run".equals(app.mode()) ? IDebugUIConstants.IMG_ACT_RUN : null;
		if (key == null) {
			return null;
		}
		final ImageDescriptor descriptor = DebugUITools.getImageDescriptor(key);
		return app.running() ? DebugUITools.getImage(key) : _resources.create(ImageDescriptor.createWithFlags(descriptor, SWT.IMAGE_DISABLE));
	}

	private void createActions() {
		_openInBrowser = new Action("Open in Browser") {
			@Override
			public void run() {
				final RunningApps.App app = selectedApp();
				if (app == null || app.url() == null) {
					return;
				}
				try {
					PlatformUI.getWorkbench().getBrowserSupport().getExternalBrowser().openURL(new URL(app.url()));
				}
				catch (final Exception e) {
					MessageDialog.openError(getSite().getShell(), "Open in Browser", "Couldn't open " + app.url() + ": " + e.getMessage());
				}
			}
		};
		_openInBrowser.setImageDescriptor(AbstractUIPlugin.imageDescriptorFromPlugin(ComponenteditorPlugin.PLUGIN_ID, "/icons/browser.png"));
		_openInBrowser.setToolTipText("Open the app in your browser (or double-click it)");

		_showConsole = new Action("Show Console") {
			@Override
			public void run() {
				final RunningApps.App app = selectedApp();
				final ILaunch launch = app == null ? null : RunningApps.launchOf(app);
				if (launch == null) {
					return;
				}
				for (final IProcess process : launch.getProcesses()) {
					final IConsole console = DebugUITools.getConsole(process);
					if (console != null) {
						ConsolePlugin.getDefault().getConsoleManager().showConsoleView(console);
						return;
					}
				}
			}
		};
		_showConsole.setImageDescriptor(ConsolePlugin.getImageDescriptor(IConsoleConstants.IMG_VIEW_CONSOLE));

		// Restart for a running app, Launch for one from the history: RunningApps.restart does either.
		_restart = new Action("Restart") {
			@Override
			public void run() {
				final RunningApps.App app = selectedApp();
				if (app != null && app.configName() != null) {
					final String verb = app.running() ? "Restart" : "Launch";
					runInBackground(verb + "ing " + app.name(), () -> RunningApps.restart(app), verb + " " + app.name(), "\"restarted\":false", "\"launched\":false");
				}
			}
		};
		// Eclipse's own "Terminate and Relaunch" icon: the run and debug icons mark the rows' modes.
		_restart.setImageDescriptor(AbstractUIPlugin.imageDescriptorFromPlugin("org.eclipse.debug.ui", "/icons/full/elcl16/restart_co.png"));

		_stop = new Action("Stop") {
			@Override
			public void run() {
				final RunningApps.App app = selectedApp();
				if (app != null) {
					runInBackground("Stopping " + app.name(), () -> {
						try {
							return RunningApps.stop(app);
						}
						catch (final Exception e) {
							return "{\"error\":\"" + e.getMessage() + "\"}";
						}
					}, "Stop " + app.name(), "\"stopped\":false");
				}
			}
		};
		_stop.setImageDescriptor(PlatformUI.getWorkbench().getSharedImages().getImageDescriptor(ISharedImages.IMG_ELCL_STOP));

		// Asks first, naming the apps: it can stop several, and an agent may be using one of them.
		_stopAll = new Action("Stop All") {
			@Override
			public void run() {
				final List<RunningApps.App> running = _apps.stream().filter(RunningApps.App::running).toList();
				if (running.isEmpty() || !MessageDialog.openConfirm(getSite().getShell(), "Stop All", RunningAppsLabels.stopAllQuestion(running))) {
					return;
				}
				runInBackground(running.size() == 1 ? "Stopping " + running.get(0).name() : "Stopping " + running.size() + " apps", () -> stopEach(running), "Stop All");
			}
		};
		_stopAll.setImageDescriptor(AbstractUIPlugin.imageDescriptorFromPlugin("org.eclipse.debug.ui", "/icons/full/elcl16/terminate_all_co.png"));
		_stopAll.setToolTipText("Stop every running app");

		_refresh = new Action("Refresh") {
			@Override
			public void run() {
				refreshSoon();
			}
		};

		// Opens Run or Debug Configurations (by the mode it ran in) with the app's configuration selected.
		_editConfiguration = new Action("Edit Launch Configuration...") {
			@Override
			public void run() {
				final RunningApps.App app = selectedApp();
				final ILaunchConfiguration config = app == null ? null : RunningApps.configurationOf(app);
				if (config == null) {
					return;
				}
				final String group = "debug".equals(app.mode()) ? IDebugUIConstants.ID_DEBUG_LAUNCH_GROUP : IDebugUIConstants.ID_RUN_LAUNCH_GROUP;
				DebugUITools.openLaunchConfigurationDialogOnGroup(getSite().getShell(), new StructuredSelection(config), group);
				refreshSoon();
			}
		};

		_clearHistory = new Action("Clear History") {
			@Override
			public void run() {
				RunningApps.clearHistory();
				refreshSoon();
			}
		};
	}

	private void contributeActions() {
		final IToolBarManager toolBar = getViewSite().getActionBars().getToolBarManager();
		toolBar.add(_openInBrowser);
		toolBar.add(_showConsole);
		toolBar.add(new Separator());
		toolBar.add(_restart);
		toolBar.add(_stop);
		toolBar.add(_stopAll);

		getViewSite().getActionBars().getMenuManager().add(_refresh);
		getViewSite().getActionBars().getMenuManager().add(_clearHistory);

		final MenuManager contextMenu = new MenuManager();
		contextMenu.setRemoveAllWhenShown(true);
		contextMenu.addMenuListener(this::fillContextMenu);
		_viewer.getTable().setMenu(contextMenu.createContextMenu(_viewer.getTable()));
	}

	private void fillContextMenu(IMenuManager menu) {
		menu.add(_openInBrowser);
		menu.add(_showConsole);
		menu.add(new Separator());
		menu.add(_restart);
		menu.add(_stop);
		menu.add(_stopAll);
		menu.add(new Separator());
		menu.add(_editConfiguration);
		menu.add(new Separator());
		menu.add(_refresh);
	}

	/**
	 * Enables what the selected app supports: a browser needs it running with a port, a console a
	 * launch Eclipse still keeps, Restart and the configuration an Eclipse launch, Stop a running
	 * app. Restart reads Launch for an app from the history.
	 */
	private void updateActions() {
		final RunningApps.App app = selectedApp();
		final boolean running = app != null && app.running();
		_openInBrowser.setEnabled(running && app.url() != null);
		_showConsole.setEnabled(app != null && RunningApps.launchOf(app) != null);
		_restart.setEnabled(app != null && app.configName() != null);
		_restart.setText(app == null || running ? "Restart" : "Launch");
		_restart.setToolTipText(app == null || running ? "Stop the app and launch it again" : "Launch the app again, in the mode it ran in");
		_stop.setEnabled(running);
		_stopAll.setEnabled(_apps.stream().anyMatch(RunningApps.App::running));
		_editConfiguration.setEnabled(app != null && app.configName() != null);
	}

	private RunningApps.App selectedApp() {
		final IStructuredSelection selection = _viewer == null ? null : _viewer.getStructuredSelection();
		return selection == null || selection.isEmpty() ? null : (RunningApps.App) selection.getFirstElement();
	}

	/**
	 * Runs a restart or stop in a job, then refreshes. The dev server answers with JSON; when it
	 * says the action didn't happen ({@link RunningAppsLabels#problemIn}), the reason is shown.
	 */
	private void runInBackground(String jobName, java.util.function.Supplier<String> work, String dialogTitle, String... failureMarkers) {
		final Job job = new Job(jobName) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				final String answer = work.get();
				final String problem = RunningAppsLabels.problemIn(answer, failureMarkers);
				final Display display = PlatformUI.getWorkbench().getDisplay();
				display.asyncExec(() -> {
					if (problem != null && _viewer != null && !_viewer.getControl().isDisposed()) {
						MessageDialog.openWarning(getSite().getShell(), dialogTitle, problem);
					}
					refreshSoon();
				});
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
		refreshSoon();
	}

	/**
	 * Stops the apps one after another, as Stop does each. Answers like a single stop: an error
	 * naming the apps that didn't stop and why, or nothing when they all did.
	 */
	private static String stopEach(List<RunningApps.App> apps) {
		final StringBuilder problems = new StringBuilder();
		for (final RunningApps.App app : apps) {
			String answer;
			try {
				answer = RunningApps.stop(app);
			}
			catch (final Exception e) {
				answer = "{\"error\":\"" + e.getMessage() + "\"}";
			}
			final String problem = RunningAppsLabels.problemIn(answer, "\"stopped\":false");
			if (problem != null) {
				problems.append(problems.length() == 0 ? "" : "; ").append(app.name()).append(": ").append(problem);
			}
		}
		return problems.length() == 0 ? "{}" : "{\"error\":\"" + problems.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
	}

	private void refreshSoon() {
		if (_refreshJob != null) {
			_refreshJob.cancel();
			_refreshJob.schedule(200);
		}
	}

	@Override
	public void setFocus() {
		_viewer.getControl().setFocus();
	}

	@Override
	public void dispose() {
		if (_launchListener != null) {
			DebugPlugin.getDefault().getLaunchManager().removeLaunchListener(_launchListener);
		}
		if (_refreshJob != null) {
			_refreshJob.stop();
		}
		super.dispose();
	}

	/** Takes a snapshot off the UI thread, shows it, and comes back in {@link #POLL_MILLIS} until the view closes. */
	private final class RefreshJob extends Job {

		private volatile boolean _stopped;

		RefreshJob() {
			super("Refresh Running Apps");
			setSystem(true);
		}

		void stop() {
			_stopped = true;
			cancel();
		}

		@Override
		protected IStatus run(IProgressMonitor monitor) {
			if (_stopped) {
				return Status.CANCEL_STATUS;
			}
			final List<RunningApps.App> apps = RunningApps.snapshot();
			PlatformUI.getWorkbench().getDisplay().asyncExec(() -> show(apps));
			if (!_stopped) {
				schedule(POLL_MILLIS);
			}
			return Status.OK_STATUS;
		}
	}

	private void show(List<RunningApps.App> apps) {
		if (_viewer == null || _viewer.getControl().isDisposed()) {
			return;
		}
		final RunningApps.App selected = selectedApp();
		_apps = apps;
		_viewer.setInput(apps);
		// setInput clears the selection; restore it by app (records are new each time).
		if (selected != null) {
			for (final RunningApps.App app : apps) {
				if (AppComparer.keyOf(app).equals(AppComparer.keyOf(selected))) {
					_viewer.setSelection(new org.eclipse.jface.viewers.StructuredSelection(app));
					break;
				}
			}
		}
		setContentDescription(RunningAppsLabels.summary(apps));
		updateActions();
	}

	/** Identifies a row by app, not by value: snapshots make new records every few seconds. */
	private static final class AppComparer implements IElementComparer {

		static String keyOf(RunningApps.App app) {
			return app.configName() != null ? "config:" + app.configName() : "app:" + app.name();
		}

		@Override
		public boolean equals(Object a, Object b) {
			if (a instanceof RunningApps.App appA && b instanceof RunningApps.App appB) {
				return keyOf(appA).equals(keyOf(appB));
			}
			return a == b || (a != null && a.equals(b));
		}

		@Override
		public int hashCode(Object element) {
			return element instanceof RunningApps.App app ? keyOf(app).hashCode() : element.hashCode();
		}
	}
}
