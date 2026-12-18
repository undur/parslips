package ng.componenteditor.runningapps;

import org.objectstyle.wolips.devserver.RunningApps;

/**
 * The texts the Running Apps view shows, kept apart from the widgets so they can be tested.
 */
final class RunningAppsLabels {

	/**
	 * How long an app may run without registering a port before it reads as "No port" rather
	 * than "Starting". Apps register as they finish starting; a big one takes a minute.
	 */
	static final long STARTING_GRACE_MILLIS = 120_000;

	private RunningAppsLabels() {
	}

	/**
	 * The app's state in a word or two. A stopped app (from the history): Stopped, or Exited with
	 * its exit value when that says it ended on its own with a failure, and how long ago. A running
	 * one: Suspended (the debugger holds threads, so requests hang),
	 * Running (its port answers), Not answering (registered, port silent), Starting (no port yet,
	 * recently launched), No port (no registration long after launch: an app that doesn't register).
	 */
	static String status(RunningApps.App app, long nowMillis) {
		if (!app.running()) {
			final String ago = agentActivity(app.endedMillis(), nowMillis);
			return stoppedHow(app.exitValue()) + (ago.isEmpty() ? "" : " " + ago);
		}
		if (app.suspendedThreads() > 0) {
			return app.suspendedThreads() == 1 ? "Suspended (1 thread)" : "Suspended (" + app.suspendedThreads() + " threads)";
		}
		if (app.port() != null) {
			return app.answering() ? "Running" : "Not answering";
		}
		if (app.startedMillis() != null && nowMillis - app.startedMillis() < STARTING_GRACE_MILLIS) {
			return "Starting";
		}
		return "No port";
	}

	/**
	 * How a run ended: "Stopped" for a clean exit or the signals a stop sends (SIGINT, SIGTERM,
	 * SIGKILL: 128 plus the signal), else "Exited (code N)", an app that gave up by itself.
	 */
	static String stoppedHow(Integer exitValue) {
		if (exitValue == null || exitValue == 0 || exitValue == 130 || exitValue == 143 || exitValue == 137) {
			return "Stopped";
		}
		return "Exited (code " + exitValue + ")";
	}

	/** The launch mode for the mode icon's tooltip; empty outside Eclipse. */
	static String mode(String mode) {
		if ("debug".equals(mode)) {
			return "Launched in debug mode";
		}
		if ("run".equals(mode)) {
			return "Launched in run mode";
		}
		return "";
	}

	/**
	 * Stop All's confirmation: the apps it stops, by name, and which of them an agent started or
	 * run outside Eclipse, since those are the ones someone else may be relying on.
	 */
	static String stopAllQuestion(java.util.List<RunningApps.App> apps) {
		final StringBuilder b = new StringBuilder(apps.size() == 1 ? "Stop this app?\n" : "Stop these " + apps.size() + " apps?\n");
		for (final RunningApps.App app : apps) {
			b.append("\n\u2022 ").append(app.name());
			if (app.port() != null) {
				b.append(" (port ").append(app.port()).append(')');
			}
			switch (app.origin()) {
				case AGENT -> b.append(", started by an agent");
				case OUTSIDE_ECLIPSE -> b.append(", started by something outside Eclipse");
				case DEVELOPER -> {
					// Yours: nothing to point out.
				}
			}
		}
		return b.toString();
	}

	/** Who started the app. */
	static String origin(RunningApps.Origin origin) {
		return switch (origin) {
			case DEVELOPER -> "You";
			case AGENT -> "Agent";
			case OUTSIDE_ECLIPSE -> "Outside Eclipse";
		};
	}

	/** The app's runtime, as the developer knows them; empty when it hasn't said. */
	static String runtime(String runtime) {
		if ("ng".equals(runtime)) {
			return "ng-objects";
		}
		if ("wo".equals(runtime)) {
			return "WebObjects";
		}
		return "";
	}

	/** How long ago something happened: "just now", "45 s", "12 min", "3 h 05 min", "2 d 4 h"; empty for null. */
	static String elapsed(Long sinceMillis, long nowMillis) {
		if (sinceMillis == null) {
			return "";
		}
		final long seconds = Math.max(0, (nowMillis - sinceMillis) / 1000);
		if (seconds < 5) {
			return "just now";
		}
		if (seconds < 60) {
			return seconds + " s";
		}
		final long minutes = seconds / 60;
		if (minutes < 60) {
			return minutes + " min";
		}
		final long hours = minutes / 60;
		if (hours < 24) {
			return String.format("%d h %02d min", hours, minutes % 60);
		}
		return (hours / 24) + " d " + (hours % 24) + " h";
	}

	/** When an agent last worked on the app, as "12 min ago"; empty when not recently. */
	static String agentActivity(Long touchedMillis, long nowMillis) {
		final String elapsed = elapsed(touchedMillis, nowMillis);
		if (elapsed.isEmpty() || "just now".equals(elapsed)) {
			return elapsed;
		}
		return elapsed + " ago";
	}

	/** The line above the table: how many apps run, and how many of them an agent started. The history doesn't count. */
	static String summary(java.util.List<RunningApps.App> allApps) {
		final java.util.List<RunningApps.App> apps = allApps.stream().filter(RunningApps.App::running).toList();
		if (apps.isEmpty()) {
			return "No apps running";
		}
		final long byAgent = apps.stream().filter(app -> app.origin() == RunningApps.Origin.AGENT).count();
		final String running = apps.size() == 1 ? "1 app running" : apps.size() + " apps running";
		return byAgent == 0 ? running : running + ", " + byAgent + " started by an agent";
	}

	private static final java.util.regex.Pattern REASON = java.util.regex.Pattern.compile("\"(?:reason|error)\":\"((?:[^\"\\\\]|\\\\.)*)\"");

	/**
	 * Why a dev-server action didn't happen, from its JSON answer; null when it did. A failure is
	 * an {@code error}, or one of {@code failureMarkers} (such as {@code "stopped":false}) with
	 * the {@code reason} after it. Only the markers count, because an answer can quote a harmless
	 * reason from a step that didn't matter: a restart's stop says "nothing was running".
	 */
	static String problemIn(String answer, String... failureMarkers) {
		if (answer == null) {
			return "No answer.";
		}
		if (answer.startsWith("{\"error\"")) {
			return reasonAt(answer, 0);
		}
		for (final String marker : failureMarkers) {
			final int at = answer.indexOf(marker);
			if (at >= 0) {
				return reasonAt(answer, at);
			}
		}
		return null;
	}

	private static String reasonAt(String answer, int from) {
		final java.util.regex.Matcher matcher = REASON.matcher(answer);
		if (matcher.find(from)) {
			return matcher.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
		}
		return "It didn't happen; the dev server gave no reason.";
	}
}
