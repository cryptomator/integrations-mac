package org.cryptomator.macos.update;

import org.cryptomator.integrations.update.UpdateFailedException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;

public class HomebrewUpdateMechanismTest {

	@Nested
	@DisplayName("AppBundle.locate(...)")
	public class LocateAppBundle {

		@ParameterizedTest
		@CsvSource({ //
				"/Applications/Cryptomator.app/Contents/MacOS/Cryptomator, /Applications/Cryptomator.app", //
				"/Users/me/Apps/Cryptomator.app/Contents/MacOS/Cryptomator, /Users/me/Apps/Cryptomator.app", //
				"/Cryptomator.app/Contents/MacOS/Cryptomator, /Cryptomator.app", //
		})
		public void testWithinBundle(String executablePath, Path expected) {
			var result = AppBundle.locate(executablePath);

			Assertions.assertEquals(expected, result.orElseThrow());
		}

		@ParameterizedTest
		@ValueSource(strings = {"", "/usr/bin/java", "/Applications/Cryptomator.app"})
		public void testOutsideBundle(String executablePath) {
			var result = AppBundle.locate(executablePath);

			Assertions.assertTrue(result.isEmpty());
		}

	}

	@Nested
	@DisplayName("isSupported()")
	public class Availability {

		@TempDir
		Path tmpDir;

		private Path prefix;
		private Path appBundle;

		@BeforeEach
		public void setup() throws IOException {
			prefix = tmpDir.resolve("homebrew");
			appBundle = Files.createDirectories(tmpDir.resolve("Applications/Cryptomator.app"));
			Files.createDirectories(prefix.resolve("Caskroom/cryptomator/.metadata"));
		}

		private void installBrew() throws IOException {
			Files.createDirectories(prefix.resolve("bin"));
			Files.createFile(prefix.resolve("bin/brew"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxr-xr-x")));
		}

		private void installCask(Path target) throws IOException {
			var versionDir = Files.createDirectories(prefix.resolve("Caskroom/cryptomator/1.2.3"));
			Files.createSymbolicLink(versionDir.resolve("Cryptomator.app"), target);
		}

		@Test
		@DisplayName("supported, if cask links to running app")
		public void testInstalledByCask() throws IOException {
			installBrew();
			installCask(appBundle);

			var inTest = new HomebrewUpdateMechanism(List.of(tmpDir.resolve("other"), prefix), appBundle);

			Assertions.assertTrue(inTest.isSupported());
		}

		@Test
		@DisplayName("unsupported, if cask is not installed")
		public void testCaskNotInstalled() throws IOException {
			installBrew();

			var inTest = new HomebrewUpdateMechanism(List.of(prefix), appBundle);

			Assertions.assertFalse(inTest.isSupported());
		}

		@Test
		@DisplayName("unsupported, if cask links to a different app")
		public void testCaskLinksToDifferentApp() throws IOException {
			installBrew();
			installCask(Files.createDirectories(tmpDir.resolve("Other/Cryptomator.app")));

			var inTest = new HomebrewUpdateMechanism(List.of(prefix), appBundle);

			Assertions.assertFalse(inTest.isSupported());
		}

		@Test
		@DisplayName("unsupported, if brew is missing")
		public void testBrewMissing() throws IOException {
			installCask(appBundle);

			var inTest = new HomebrewUpdateMechanism(List.of(prefix), appBundle);

			Assertions.assertFalse(inTest.isSupported());
		}

		@Test
		@DisplayName("unsupported, if not running from an app bundle")
		public void testNotRunningFromAppBundle() throws IOException {
			installBrew();
			installCask(appBundle);

			var inTest = new HomebrewUpdateMechanism(List.of(prefix), null);

			Assertions.assertFalse(inTest.isSupported());
		}

	}

	@Nested
	@DisplayName("checkForUpdate(...)")
	public class CheckForUpdate {

		// a mechanism, whose `brew outdated` invocation yields the given result
		private HomebrewUpdateMechanism mechanismWithBrewResult(int exitCode, String stdout) {
			return new HomebrewUpdateMechanism(List.of(), null) {
				@Override
				BrewResult runBrew(Duration timeout, List<String> args) {
					Assertions.assertEquals(List.of("outdated", "--cask", "--greedy", "--json=v2", "cryptomator"), args);
					return new BrewResult(exitCode, stdout, "");
				}
			};
		}

		// brew exits with status 1, if the cask is outdated
		private HomebrewUpdateMechanism mechanismWithOutdatedCask(String currentVersion, boolean pinned) {
			return mechanismWithBrewResult(1, """
					{
					  "formulae": [],
					  "casks": [
					    {
					      "name": "cryptomator",
					      "installed_versions": ["1.19.6"],
					      "current_version": "%s",
					      "pinned": %s,
					      "pinned_version": null
					    }
					  ]
					}
					""".formatted(currentVersion, pinned));
		}

		@Test
		@DisplayName("update available, if cask is outdated")
		public void testOutdated() throws UpdateFailedException {
			var inTest = mechanismWithOutdatedCask("1.19.7", false);

			var result = inTest.checkForUpdate("1.19.6", null);

			Assertions.assertNotNull(result);
			Assertions.assertEquals("1.19.7", result.version());
			Assertions.assertSame(inTest, result.updateMechanism());
		}

		@Test
		@DisplayName("no update, if cask is up-to-date")
		public void testUpToDate() throws UpdateFailedException {
			var inTest = mechanismWithBrewResult(0, """
					{
					  "formulae": [],
					  "casks": []
					}
					""");

			var result = inTest.checkForUpdate("1.19.7", null);

			Assertions.assertNull(result);
		}

		@Test
		@DisplayName("no update, if cask is pinned")
		public void testPinned() throws UpdateFailedException {
			var inTest = mechanismWithOutdatedCask("1.19.7", true);

			var result = inTest.checkForUpdate("1.19.6", null);

			Assertions.assertNull(result);
		}

		@Test
		@DisplayName("no update, if cask is outdated but app is not")
		public void testAppAlreadyUpdated() throws UpdateFailedException {
			var inTest = mechanismWithOutdatedCask("1.19.7", false);

			var result = inTest.checkForUpdate("1.19.7", null);

			Assertions.assertNull(result);
		}

		@Test
		@DisplayName("fails, if brew output is not JSON")
		public void testMalformedOutput() {
			var inTest = mechanismWithBrewResult(0, "Error: something went wrong");

			Assertions.assertThrows(UpdateFailedException.class, () -> inTest.checkForUpdate("1.19.6", null));
		}

		@Test
		@DisplayName("fails, if brew exits with an error instead of a result")
		public void testBrewError() {
			var inTest = mechanismWithBrewResult(1, "");

			Assertions.assertThrows(UpdateFailedException.class, () -> inTest.checkForUpdate("1.19.6", null));
		}

		@Test
		@DisplayName("fails, if brew can not be run")
		public void testBrewUnavailable() {
			var inTest = new HomebrewUpdateMechanism(List.of(), null); // no brew available

			Assertions.assertThrows(UpdateFailedException.class, () -> inTest.checkForUpdate("1.19.6", null));
		}

	}

}
