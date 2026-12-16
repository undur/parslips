package org.objectstyle.wolips.devserver;

import static org.junit.Assert.*;

import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.Launch;
import org.junit.Test;

/**
 * Who started a launch ({@link LaunchOrigins}), and where an app answers in a browser.
 */
public class RunningAppsTest {

	private static ILaunch newLaunch() {
		return new Launch(null, "run", null);
	}

	@Test
	public void aLaunchTheDevServerMadeIsAnAgents() {
		final ILaunch launch = newLaunch();
		LaunchOrigins.recordLaunch(launch);
		assertEquals(RunningApps.Origin.AGENT, LaunchOrigins.of(launch));
	}

	@Test
	public void aLaunchTheDevServerDidntMakeIsTheDevelopers() {
		assertEquals(RunningApps.Origin.DEVELOPER, LaunchOrigins.of(newLaunch()));
		assertEquals(RunningApps.Origin.DEVELOPER, LaunchOrigins.of(null));
	}

	@Test
	public void aLaunchMadeForTheDeveloperIsTheDevelopers() {
		final ILaunch launch = newLaunch();
		final ILaunch returned = LaunchOrigins.asDeveloper(() -> {
			LaunchOrigins.recordLaunch(launch);
			return launch;
		});
		assertSame(launch, returned);
		assertEquals(RunningApps.Origin.DEVELOPER, LaunchOrigins.of(launch));

		// Only inside the call: the next dev-server launch on this thread is an agent's again.
		final ILaunch next = newLaunch();
		LaunchOrigins.recordLaunch(next);
		assertEquals(RunningApps.Origin.AGENT, LaunchOrigins.of(next));
	}

	@Test
	public void anNgAppAnswersAtItsRootAndAWebObjectsAppAtItsWoa() {
		assertEquals("http://localhost:1200/", RunningApps.url("ng", 1200, "MyApp"));
		assertEquals("http://localhost:1201/cgi-bin/WebObjects/MyApp.woa/", RunningApps.url("wo", 1201, "MyApp"));
		assertEquals("an app that didn't say its runtime", "http://localhost:1202/", RunningApps.url(null, 1202, "MyApp"));
		assertNull("no port, no address", RunningApps.url("ng", null, "MyApp"));
	}
}
