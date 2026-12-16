package org.objectstyle.wolips.devserver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.model.IProcess;
import org.objectstyle.wolips.componenteditor.ComponenteditorPlugin;

/**
 * The apps that ran and stopped: the latest run of each application launch configuration, most
 * recently ended first, for the Running Apps view's history rows.
 *
 * <p>A run is recorded when its process terminates, with what was known about it then: the name,
 * runtime and port it registered, its mode, who started it ({@link LaunchOrigins}, read at that
 * point because its record goes when Eclipse removes the launch), and its exit value.
 *
 * <p>Kept in the plugin's state location, so the history survives restarting Eclipse, which is
 * when "what was I running?" is most worth answering. The file is one tab-separated line per run;
 * {@link #encode} and {@link #decode} are the format.
 */
final class LaunchHistory {

	/**
	 * One finished run.
	 *
	 * @param configName its launch configuration
	 * @param projectName the configuration's project; null when unknown
	 * @param appName the name it registered under; null when it didn't register
	 * @param runtime "ng" or "wo" as it registered; null when it didn't
	 * @param port the port it registered; null when it didn't
	 * @param mode "run" or "debug"
	 * @param startedMillis when it was launched (epoch millis); null when unknown
	 * @param endedMillis when its process ended (epoch millis)
	 * @param exitValue its exit value; null when unavailable
	 * @param origin who started it
	 */
	record Run(String configName, String projectName, String appName, String runtime, Integer port, String mode,
			Long startedMillis, long endedMillis, Integer exitValue, RunningApps.Origin origin) {
	}

	/** How many runs are kept: one per configuration, so this is how many different apps. */
	static final int MAX_RUNS = 20;

	private static final String FILE_NAME = "launch-history.txt";

	/** Most recently ended first, at most one per configuration. */
	private static final List<Run> _runs = new ArrayList<>();

	private static boolean _installed;

	private LaunchHistory() {
	}

	/** Loads the saved history and starts recording runs as they end. Idempotent. */
	static synchronized void install() {
		if (_installed) {
			return;
		}
		_installed = true;
		final Path file = file();
		if (file != null && Files.isReadable(file)) {
			try {
				_runs.addAll(decode(Files.readString(file, StandardCharsets.UTF_8)));
			}
			catch (final IOException e) {
				ComponenteditorPlugin.getDefault().log(e);
			}
		}
		DebugPlugin.getDefault().addDebugEventListener(events -> {
			for (final DebugEvent event : events) {
				if (event.getKind() == DebugEvent.TERMINATE && event.getSource() instanceof IProcess process) {
					recordEnd(process);
				}
			}
		});
	}

	/** The finished runs, most recently ended first. */
	static synchronized List<Run> runs() {
		return List.copyOf(_runs);
	}

	/** Forgets every finished run. */
	static synchronized void clear() {
		_runs.clear();
		save();
	}

	/** Adds a run, replacing the configuration's earlier one, and keeps at most {@link #MAX_RUNS}. */
	static synchronized void add(Run run) {
		addTo(_runs, run);
		save();
	}

	/** The list logic of {@link #add}, apart from the saving, for tests. */
	static void addTo(List<Run> runs, Run run) {
		runs.removeIf(existing -> existing.configName().equals(run.configName()));
		runs.add(0, run);
		while (runs.size() > MAX_RUNS) {
			runs.remove(runs.size() - 1);
		}
	}

	private static void recordEnd(IProcess process) {
		try {
			final ILaunch launch = process.getLaunch();
			final ILaunchConfiguration config = launch == null ? null : launch.getLaunchConfiguration();
			if (config == null || !LaunchConfigs.isJavaApplication(config)) {
				return;
			}
			final String projectName = LaunchConfigs.projectNameOf(config);
			final AppRegistry.Entry registered = AppRegistry.forLaunchConfig(config.getName(), projectName);
			Integer exitValue = null;
			try {
				exitValue = process.getExitValue();
			}
			catch (final Exception e) {
				// Not available from this process; the history shows no exit value.
			}
			add(new Run(config.getName(), projectName,
					registered != null ? registered.name : null,
					registered != null ? registered.runtime : null,
					registered != null ? registered.port : null,
					launch.getLaunchMode(),
					RunningApps.startedMillis(launch),
					System.currentTimeMillis(),
					exitValue,
					LaunchOrigins.of(launch)));
		}
		catch (final Exception e) {
			ComponenteditorPlugin.getDefault().log(e);
		}
	}

	private static void save() {
		final Path file = file();
		if (file == null) {
			return;
		}
		try {
			Files.writeString(file, encode(_runs), StandardCharsets.UTF_8);
		}
		catch (final IOException e) {
			ComponenteditorPlugin.getDefault().log(e);
		}
	}

	/** The history file; null outside a running plugin (in tests, say). */
	private static Path file() {
		try {
			return ComponenteditorPlugin.getDefault().getStateLocation().append(FILE_NAME).toFile().toPath();
		}
		catch (final Exception e) {
			return null;
		}
	}

	/** The runs as lines of tab-separated fields, an empty field for null. */
	static String encode(List<Run> runs) {
		final StringBuilder b = new StringBuilder();
		for (final Run run : runs) {
			b.append(field(run.configName())).append('\t')
					.append(field(run.projectName())).append('\t')
					.append(field(run.appName())).append('\t')
					.append(field(run.runtime())).append('\t')
					.append(field(run.port())).append('\t')
					.append(field(run.mode())).append('\t')
					.append(field(run.startedMillis())).append('\t')
					.append(run.endedMillis()).append('\t')
					.append(field(run.exitValue())).append('\t')
					.append(run.origin().name()).append('\n');
		}
		return b.toString();
	}

	/** Reads what {@link #encode} wrote; a line it can't read is skipped, not fatal. */
	static List<Run> decode(String text) {
		final List<Run> runs = new ArrayList<>();
		for (final String line : text.split("\n")) {
			final String[] f = line.split("\t", -1);
			if (f.length != 10 || f[0].isEmpty()) {
				continue;
			}
			try {
				runs.add(new Run(f[0], text(f[1]), text(f[2]), text(f[3]), integer(f[4]), text(f[5]), longValue(f[6]),
						Long.parseLong(f[7]), integer(f[8]), RunningApps.Origin.valueOf(f[9])));
			}
			catch (final IllegalArgumentException e) {
				// A line from a damaged or future file: skip it.
			}
		}
		return runs;
	}

	/** A value as a field: tabs and line breaks (which no sane config name has) become spaces. */
	private static String field(Object value) {
		return value == null ? "" : value.toString().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
	}

	private static String text(String field) {
		return field.isEmpty() ? null : field;
	}

	private static Integer integer(String field) {
		return field.isEmpty() ? null : Integer.valueOf(field);
	}

	private static Long longValue(String field) {
		return field.isEmpty() ? null : Long.valueOf(field);
	}
}
