package ng.componenteditor.runningapps;

import static org.junit.Assert.*;

import java.util.List;

import org.junit.Test;
import org.objectstyle.wolips.devserver.RunningApps;
import org.objectstyle.wolips.devserver.RunningApps.Origin;

/**
 * The Running Apps view's texts: an app's state, who started it, how long ago things happened,
 * the summary line, and why a restart or stop didn't happen.
 */
public class RunningAppsLabelsTest {

	private static final long NOW = 1_800_000_000_000L;

	private static RunningApps.App app(Integer port, boolean answering, Long startedMillis, int suspendedThreads, Origin origin) {
		return new RunningApps.App("MyApp", "MyApp - Local", "MyApp", "ng", port, "123", "debug", startedMillis, origin, null, answering, suspendedThreads, false, null, null);
	}

	/** An app from the history: it stopped at {@code endedMillis} with {@code exitValue}. */
	private static RunningApps.App stopped(long endedMillis, Integer exitValue) {
		return new RunningApps.App("MyApp", "MyApp - Local", "MyApp", "ng", 1200, null, "run", endedMillis - 600_000, Origin.DEVELOPER, null, false, 0, false, endedMillis, exitValue);
	}

	@Test
	public void aStoppedAppSaysHowAndWhenItEnded() {
		assertEquals("Stopped 12 min ago", RunningAppsLabels.status(stopped(NOW - 12 * 60_000, 143), NOW));
		assertEquals("Exited (code 1) 3 min ago", RunningAppsLabels.status(stopped(NOW - 3 * 60_000, 1), NOW));
		assertEquals("Stopped just now", RunningAppsLabels.status(stopped(NOW, null), NOW));
	}

	@Test
	public void aStopIsNotAFailureButGivingUpIs() {
		assertEquals("a clean exit", "Stopped", RunningAppsLabels.stoppedHow(0));
		assertEquals("SIGINT", "Stopped", RunningAppsLabels.stoppedHow(130));
		assertEquals("SIGKILL", "Stopped", RunningAppsLabels.stoppedHow(137));
		assertEquals("SIGTERM, Eclipse's terminate", "Stopped", RunningAppsLabels.stoppedHow(143));
		assertEquals("no exit value known", "Stopped", RunningAppsLabels.stoppedHow(null));
		assertEquals("Exited (code 1)", RunningAppsLabels.stoppedHow(1));
		assertEquals("Exited (code 255)", RunningAppsLabels.stoppedHow(255));
	}

	@Test
	public void theModeTooltipNamesTheMode() {
		assertEquals("Launched in debug mode", RunningAppsLabels.mode("debug"));
		assertEquals("Launched in run mode", RunningAppsLabels.mode("run"));
		assertEquals("outside Eclipse", "", RunningAppsLabels.mode(null));
	}

	@Test
	public void stopAllNamesTheAppsAndWhoElseStartedThem() {
		final RunningApps.App mine = app(1200, true, NOW, 0, Origin.DEVELOPER);
		final RunningApps.App agents = new RunningApps.App("Other", "Other - Local", "Other", "wo", 1201, null, "run", NOW, Origin.AGENT, null, true, 0, false, null, null);
		final RunningApps.App outside = new RunningApps.App("Shell", null, null, "ng", 1202, "9", null, null, Origin.OUTSIDE_ECLIPSE, null, true, 0, false, null, null);
		assertEquals("Stop this app?\n\n\u2022 MyApp (port 1200)", RunningAppsLabels.stopAllQuestion(List.of(mine)));
		assertEquals("Stop these 3 apps?\n"
				+ "\n\u2022 MyApp (port 1200)"
				+ "\n\u2022 Other (port 1201), started by an agent"
				+ "\n\u2022 Shell (port 1202), started by something outside Eclipse",
				RunningAppsLabels.stopAllQuestion(List.of(mine, agents, outside)));
	}

	@Test
	public void theSummaryLeavesOutTheHistory() {
		assertEquals("No apps running", RunningAppsLabels.summary(List.of(stopped(NOW, 0))));
		assertEquals("1 app running", RunningAppsLabels.summary(List.of(app(1200, true, NOW, 0, Origin.DEVELOPER), stopped(NOW, 0))));
	}

	@Test
	public void statusReflectsPortSuspensionAndStartup() {
		assertEquals("Running", RunningAppsLabels.status(app(1200, true, NOW - 60_000, 0, Origin.DEVELOPER), NOW));
		assertEquals("Not answering", RunningAppsLabels.status(app(1200, false, NOW - 60_000, 0, Origin.DEVELOPER), NOW));
		assertEquals("Starting", RunningAppsLabels.status(app(null, false, NOW - 30_000, 0, Origin.DEVELOPER), NOW));
		assertEquals("No port", RunningAppsLabels.status(app(null, false, NOW - RunningAppsLabels.STARTING_GRACE_MILLIS - 1, 0, Origin.DEVELOPER), NOW));
		assertEquals("No port", RunningAppsLabels.status(app(null, false, null, 0, Origin.DEVELOPER), NOW));
	}

	@Test
	public void suspendedThreadsOutrankEverythingElse() {
		assertEquals("Suspended (1 thread)", RunningAppsLabels.status(app(1200, true, NOW, 1, Origin.DEVELOPER), NOW));
		assertEquals("Suspended (3 threads)", RunningAppsLabels.status(app(1200, true, NOW, 3, Origin.DEVELOPER), NOW));
	}

	@Test
	public void originAndRuntimeReadAsTheDeveloperSaysThem() {
		assertEquals("You", RunningAppsLabels.origin(Origin.DEVELOPER));
		assertEquals("Agent", RunningAppsLabels.origin(Origin.AGENT));
		assertEquals("Outside Eclipse", RunningAppsLabels.origin(Origin.OUTSIDE_ECLIPSE));
		assertEquals("ng-objects", RunningAppsLabels.runtime("ng"));
		assertEquals("WebObjects", RunningAppsLabels.runtime("wo"));
		assertEquals("", RunningAppsLabels.runtime(null));
	}

	@Test
	public void elapsedTimeGrowsItsUnits() {
		assertEquals("", RunningAppsLabels.elapsed(null, NOW));
		assertEquals("just now", RunningAppsLabels.elapsed(NOW - 2_000, NOW));
		assertEquals("45 s", RunningAppsLabels.elapsed(NOW - 45_000, NOW));
		assertEquals("12 min", RunningAppsLabels.elapsed(NOW - 12 * 60_000, NOW));
		assertEquals("3 h 05 min", RunningAppsLabels.elapsed(NOW - (3 * 60 + 5) * 60_000L, NOW));
		assertEquals("2 d 4 h", RunningAppsLabels.elapsed(NOW - (52 * 60) * 60_000L, NOW));
		assertEquals("a clock running behind doesn't go negative", "just now", RunningAppsLabels.elapsed(NOW + 10_000, NOW));
	}

	@Test
	public void agentActivityReadsAsAgo() {
		assertEquals("", RunningAppsLabels.agentActivity(null, NOW));
		assertEquals("just now", RunningAppsLabels.agentActivity(NOW - 1_000, NOW));
		assertEquals("12 min ago", RunningAppsLabels.agentActivity(NOW - 12 * 60_000, NOW));
	}

	@Test
	public void summaryCountsAppsAndThoseAnAgentStarted() {
		assertEquals("No apps running", RunningAppsLabels.summary(List.of()));
		assertEquals("1 app running", RunningAppsLabels.summary(List.of(app(1200, true, NOW, 0, Origin.DEVELOPER))));
		assertEquals("2 apps running, 1 started by an agent",
				RunningAppsLabels.summary(List.of(app(1200, true, NOW, 0, Origin.DEVELOPER), app(1201, true, NOW, 0, Origin.AGENT))));
	}

	@Test
	public void aFailedActionGivesItsReason() {
		assertEquals("port 1200 is in use by \"Other\"", RunningAppsLabels.problemIn(
				"{\"stop\":{\"stopped\":true},\"launch\":{\"launched\":false,\"reason\":\"port 1200 is in use by \\\"Other\\\"\"}}",
				"\"restarted\":false", "\"launched\":false"));
		assertEquals("no running Eclipse launch", RunningAppsLabels.problemIn(
				"{\"stopped\":false,\"reason\":\"no running Eclipse launch\"}", "\"stopped\":false"));
		assertEquals("missing required parameter", RunningAppsLabels.problemIn("{\"error\":\"missing required parameter\"}"));
	}

	@Test
	public void aHarmlessReasonFromAnotherStepIsNoProblem() {
		// A restart of an app that had just died: its stop step says so, and the launch worked.
		assertNull(RunningAppsLabels.problemIn(
				"{\"stop\":{\"stopped\":false,\"reason\":\"nothing was running\"},\"launch\":{\"launched\":true,\"config\":\"MyApp\"}}",
				"\"restarted\":false", "\"launched\":false"));
		assertNull(RunningAppsLabels.problemIn("{\"stopped\":true,\"app\":\"MyApp\",\"via\":\"eclipse\"}", "\"stopped\":false"));
	}
}
