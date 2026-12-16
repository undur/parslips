package org.objectstyle.wolips.devserver;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;

/**
 * What's running, for the developer: one {@link App} per running application, combining what
 * the dev server already tracks for agents. That's Eclipse's launches, what each app registered
 * (port, pid, runtime), whether its port answers, who started it ({@link LaunchOrigins}), when an
 * agent last worked on it ({@link ActivityLog}) and suspended threads. Also the actions the
 * Running Apps view offers, done exactly as the dev server does them.
 *
 * <p>The only public entry to the dev server's internals, so the view stays outside its package.
 *
 * <p>{@link #snapshot()} probes ports (up to 250 ms each for one that doesn't answer), and
 * {@link #stop} and {@link #restart} wait for processes: call them off the UI thread.
 */
public final class RunningApps {

	/** Who started an app. */
	public enum Origin {
		/** From Eclipse's own launch UI (or the Running Apps view). */
		DEVELOPER,
		/** Through the dev server: an agent's {@code /launch} or {@code /restart}. */
		AGENT,
		/** Not an Eclipse launch at all: the app registered with the dev server but runs elsewhere (a terminal, say). */
		OUTSIDE_ECLIPSE
	}

	/**
	 * One running application.
	 *
	 * @param name the name the app registered under, else its launch configuration's
	 * @param configName the launch configuration; null for an app started outside Eclipse
	 * @param projectName the configuration's project; null outside Eclipse
	 * @param runtime "ng" or "wo" as the app registered it; null when it hasn't (yet)
	 * @param port the port it registered; null when it hasn't (yet)
	 * @param pid the process id it registered; null when it didn't send one
	 * @param mode "run" or "debug"; null outside Eclipse
	 * @param startedMillis when it was launched (epoch millis); null when unknown
	 * @param origin who started it
	 * @param agentTouchedMillis when an agent last worked on it through the dev server; null for not recently
	 * @param answering whether its registered port answers right now
	 * @param suspendedThreads how many of its threads the debugger has suspended
	 * @param portOverridden whether it was launched on another port than its configuration's ({@code /launch?port=})
	 * @param endedMillis when it stopped (epoch millis); null while it runs
	 * @param exitValue the exit value it stopped with; null while it runs, or when unavailable
	 */
	public record App(String name, String configName, String projectName, String runtime, Integer port, String pid, String mode,
			Long startedMillis, Origin origin, Long agentTouchedMillis, boolean answering, int suspendedThreads, boolean portOverridden,
			Long endedMillis, Integer exitValue) {

		/** Whether it runs now; false for a run from the history. */
		public boolean running() {
			return endedMillis == null;
		}

		/** The app's address in a browser; null until it has registered a port. */
		public String url() {
			return RunningApps.url(runtime, port, name);
		}
	}

	private RunningApps() {
	}

	/**
	 * The running apps: every live launch of a Java application configuration, then every app that
	 * registered and answers but isn't one of those launches; then the history, the latest finished
	 * run of each configuration that isn't running now and still exists, most recently ended first.
	 * Probes ports, so not on the UI thread.
	 */
	public static List<App> snapshot() {
		LaunchHistory.install();
		final List<App> apps = new ArrayList<>();
		final Set<String> registeredNamesSeen = new HashSet<>();
		final Set<String> javaApplicationConfigs = new HashSet<>();
		for (final ILaunchConfiguration config : LaunchConfigs.all()) {
			javaApplicationConfigs.add(config.getName());
		}

		for (final ILaunch launch : DebugPlugin.getDefault().getLaunchManager().getLaunches()) {
			final ILaunchConfiguration config = launch.getLaunchConfiguration();
			if (config == null || !javaApplicationConfigs.contains(config.getName()) || LaunchLiveness.isOver(launch)) {
				continue;
			}
			final String configName = config.getName();
			final String projectName = LaunchConfigs.projectNameOf(config);
			final AppRegistry.Entry registered = AppRegistry.forLaunchConfig(configName, projectName);
			if (registered != null) {
				registeredNamesSeen.add(registered.name);
			}
			final List<String> names = registered == null ? List.of(configName, projectName) : List.of(configName, projectName, registered.name);
			apps.add(new App(
					registered != null ? registered.name : configName,
					configName,
					projectName,
					registered != null ? registered.runtime : null,
					registered != null ? registered.port : null,
					registered != null ? registered.pid : null,
					launch.getLaunchMode(),
					startedMillis(launch),
					LaunchOrigins.of(launch),
					ActivityLog.lastTouchedMillis(names),
					registered != null && AppRegistry.isReachable(registered),
					ThreadsHandler.suspendedIn(configName).size(),
					config.isWorkingCopy(),
					null,
					null));
		}

		// Apps that registered but aren't an Eclipse launch: started from a terminal, or by
		// another Eclipse. Only those that answer; a dead registration is just stale.
		for (final AppRegistry.Entry entry : AppRegistry.all()) {
			if (registeredNamesSeen.contains(entry.name) || !AppRegistry.isReachable(entry)) {
				continue;
			}
			apps.add(new App(entry.name, null, null, entry.runtime, entry.port, entry.pid, null, null, Origin.OUTSIDE_ECLIPSE,
					ActivityLog.lastTouchedMillis(List.of(entry.name)), true, 0, false, null, null));
		}

		final Set<String> runningConfigs = new HashSet<>();
		for (final App app : apps) {
			if (app.configName() != null) {
				runningConfigs.add(app.configName());
			}
		}
		apps.addAll(history(LaunchHistory.runs(), runningConfigs, javaApplicationConfigs));
		return apps;
	}

	/**
	 * The history rows: each finished run whose configuration isn't running now (its running row
	 * says more) and still exists (one that was deleted can't be launched again or edited).
	 */
	static List<App> history(List<LaunchHistory.Run> runs, Set<String> runningConfigs, Set<String> existingConfigs) {
		final List<App> apps = new ArrayList<>();
		for (final LaunchHistory.Run run : runs) {
			if (runningConfigs.contains(run.configName()) || !existingConfigs.contains(run.configName())) {
				continue;
			}
			final List<String> names = run.appName() == null ? List.of(run.configName()) : List.of(run.configName(), run.appName());
			apps.add(new App(
					run.appName() != null ? run.appName() : run.configName(),
					run.configName(),
					run.projectName(),
					run.runtime(),
					run.port(),
					null,
					run.mode(),
					run.startedMillis(),
					run.origin(),
					ActivityLog.lastTouchedMillis(names),
					false,
					0,
					false,
					run.endedMillis(),
					run.exitValue()));
		}
		return apps;
	}

	/** Forgets the finished runs; the running apps stay. */
	public static void clearHistory() {
		LaunchHistory.clear();
	}

	/**
	 * The launch configuration to edit for an app: the saved one, even when the app runs on an
	 * unsaved copy ({@code /launch?port=}). Null outside Eclipse or when it no longer exists.
	 */
	public static ILaunchConfiguration configurationOf(App app) {
		if (app.configName() == null) {
			return null;
		}
		for (final ILaunchConfiguration config : LaunchConfigs.all()) {
			if (config.getName().equals(app.configName())) {
				return config;
			}
		}
		return null;
	}

	/**
	 * Stops the app the way {@code /stop} does: terminates its launch, or for an app outside
	 * Eclipse, sends its registered pid SIGTERM. Returns the dev server's JSON answer.
	 */
	public static String stop(App app) throws Exception {
		return new StopHandler().handle(Map.of("app", app.configName() != null ? app.configName() : app.name()));
	}

	/**
	 * Restarts the app the way {@code /restart} does (stop, wait, launch), recorded as started by
	 * the developer; for an app from the history that's just the launch. It comes back in the mode
	 * it ran in (run or debug), and an app launched on another port than its configuration's keeps
	 * that port. Returns the dev server's JSON answer.
	 */
	public static String restart(App app) {
		final Map<String, String> params = new java.util.HashMap<>();
		params.put("app", app.configName());
		if (app.mode() != null) {
			params.put("mode", app.mode());
		}
		if (app.portOverridden() && app.port() != null) {
			params.put("port", String.valueOf(app.port()));
		}
		return LaunchOrigins.asDeveloper(() -> {
			try {
				return new RestartHandler().handle(params);
			}
			catch (final Exception e) {
				return "{\"reason\":\"" + DevServerJson.escape(String.valueOf(e.getMessage())) + "\"}";
			}
		});
	}

	/**
	 * The launch of an app's configuration, for its console: the running one, or for an app from the
	 * history its latest launch while Eclipse still keeps it. Null outside Eclipse or once it's gone.
	 */
	public static ILaunch launchOf(App app) {
		if (app.configName() == null) {
			return null;
		}
		if (app.running()) {
			return LaunchHandler.findRunningLaunch(app.configName());
		}
		ILaunch latest = null;
		for (final ILaunch launch : DebugPlugin.getDefault().getLaunchManager().getLaunches()) {
			final ILaunchConfiguration config = launch.getLaunchConfiguration();
			if (config != null && config.getName().equals(app.configName())) {
				latest = launch;
			}
		}
		return latest;
	}

	/**
	 * Where an app answers in a browser: an ng app at its root, a WebObjects app at its
	 * {@code .woa} URL (which a wonder-slim app's router also answers with its main page), and
	 * an app that didn't say its runtime at its root. Null without a port.
	 */
	static String url(String runtime, Integer port, String name) {
		if (port == null) {
			return null;
		}
		if ("wo".equals(runtime) && name != null && !name.isEmpty()) {
			return "http://localhost:" + port + "/cgi-bin/WebObjects/" + name + ".woa/";
		}
		return "http://localhost:" + port + "/";
	}

	/** When a launch started, as Eclipse stamps it; null when it didn't. */
	static Long startedMillis(ILaunch launch) {
		final String timestamp = launch.getAttribute(DebugPlugin.ATTR_LAUNCH_TIMESTAMP);
		if (timestamp == null) {
			return null;
		}
		try {
			return Long.parseLong(timestamp);
		}
		catch (final NumberFormatException e) {
			return null;
		}
	}
}
