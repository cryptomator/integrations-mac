package org.cryptomator.macos.update;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.cryptomator.integrations.common.CheckAvailability;
import org.cryptomator.integrations.common.LocalizedDisplayName;
import org.cryptomator.integrations.common.OperatingSystem;
import org.cryptomator.integrations.update.UpdateFailedException;
import org.cryptomator.integrations.update.UpdateMechanism;
import org.cryptomator.integrations.update.UpdateStep;
import org.cryptomator.integrations.update.UpdateStepAdapter;
import org.cryptomator.macos.common.Localization;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Updates Cryptomator using Homebrew, if it has been installed via the {@code cryptomator} cask.
 */
@CheckAvailability
@OperatingSystem(OperatingSystem.Value.MAC)
@LocalizedDisplayName(bundle = "MacIntegrationsBundle", key = "org.cryptomator.macos.update.brew.displayName")
public class HomebrewUpdateMechanism implements UpdateMechanism<HomebrewUpdateInfo> {

	private static final Logger LOG = LoggerFactory.getLogger(HomebrewUpdateMechanism.class);
	private static final String CASK = "cryptomator";
	private static final List<Path> HOMEBREW_PREFIXES = List.of(Path.of("/opt/homebrew"), Path.of("/usr/local")); // Apple Silicon, Intel
	private static final Duration CHECK_TIMEOUT = Duration.ofSeconds(60);
	private static final Duration FETCH_TIMEOUT = Duration.ofMinutes(30);
	private static final Duration LOOKUP_TIMEOUT = Duration.ofSeconds(15);
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final Map<String, String> BREW_ENV = Map.of( //
			// don't update Homebrew itself, but still refresh the cask metadata from Homebrew's API:
			"HOMEBREW_NO_AUTO_UPDATE", "1", //
			"HOMEBREW_FORCE_API_AUTO_UPDATE", "1", //
			// don't clean up unrelated formulae and casks:
			"HOMEBREW_NO_INSTALL_CLEANUP", "1", //
			"HOMEBREW_NO_ENV_HINTS", "1", //
			"HOMEBREW_NO_COLOR", "1");

	private final Path appBundle;
	private final Path brew; // null, if the app bundle is not managed by Homebrew

	public HomebrewUpdateMechanism() {
		this(HOMEBREW_PREFIXES, AppBundle.current());
	}

	// visible for testing
	HomebrewUpdateMechanism(List<Path> homebrewPrefixes, Path appBundle) {
		this.appBundle = appBundle;
		this.brew = findBrew(homebrewPrefixes, appBundle).orElse(null);
	}

	// finds the brew executable of the Homebrew installation, whose cask installed the given app bundle
	private static Optional<Path> findBrew(List<Path> homebrewPrefixes, Path appBundle) {
		return homebrewPrefixes.stream() //
				.filter(prefix -> isInstalledByCask(prefix, appBundle)) //
				.map(prefix -> prefix.resolve("bin/brew")) //
				.filter(Files::isExecutable) //
				.findFirst();
	}

	// Homebrew moves the app to its target location and leaves a symlink at <prefix>/Caskroom/<cask>/<version>/Cryptomator.app
	private static boolean isInstalledByCask(Path homebrewPrefix, Path appBundle) {
		var caskDir = homebrewPrefix.resolve("Caskroom").resolve(CASK);
		try (var versionDirs = Files.newDirectoryStream(caskDir, Files::isDirectory)) {
			for (var versionDir : versionDirs) {
				var installedApp = versionDir.resolve(appBundle.getFileName());
				if (Files.exists(installedApp) && Files.isSameFile(installedApp, appBundle)) {
					return true;
				}
			}
			return false;
		} catch (IOException _) {
			return false; // most likely the cask is not installed
		}
	}

	/**
	 * Checks whether the running application has been installed via Homebrew.
	 *
	 * @return {@code true} if the app bundle is managed by the {@code cryptomator} cask
	 */
	@CheckAvailability
	public boolean isSupported() {
		return brew != null;
	}

	@Override
	public HomebrewUpdateInfo checkForUpdate(String currentVersion, HttpClient httpClient) throws UpdateFailedException {
		try {
			var args = List.of("outdated", "--cask", "--greedy", "--json=v2", CASK);
			var result = runBrew(CHECK_TIMEOUT, args);
			// brew exits with status 1 if the named cask is outdated, but also on errors. The latter don't print any JSON:
			if (result.exitCode() > 1 || (result.exitCode() == 1 && result.stdout().isBlank())) {
				throw failed(args, result);
			}
			var response = MAPPER.readValue(result.stdout(), OutdatedResponse.class);
			return response.casks().stream() //
					.filter(cask -> CASK.equals(cask.name()) && !cask.pinned()) // a pinned cask won't be upgraded by Homebrew
					.map(OutdatedCask::currentVersion) //
					.filter(Objects::nonNull) //
					// the cask may be outdated despite the app being up-to-date, if it has been updated by other means:
					.filter(updateVersion -> UpdateMechanism.isUpdateAvailable(updateVersion, currentVersion)) //
					.findAny() //
					.map(updateVersion -> new HomebrewUpdateInfo(updateVersion, this)) //
					.orElse(null);
		} catch (IOException e) {
			throw new UpdateFailedException("Check for updates via Homebrew failed.", e);
		} catch (InterruptedException _) {
			Thread.currentThread().interrupt();
			LOG.debug("Update check interrupted.");
			return null;
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record OutdatedResponse(@JsonProperty("casks") List<OutdatedCask> casks) {

		OutdatedResponse {
			casks = casks == null ? List.of() : casks;
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record OutdatedCask( //
			@JsonProperty("name") String name, //
			@JsonProperty("current_version") String currentVersion, //
			@JsonProperty("pinned") boolean pinned //
	) {}

	@Override
	public UpdateStep firstStep(HomebrewUpdateInfo updateInfo) {
		return new FetchStep();
	}

	// downloads the cask's artifact and verifies its checksum while the app is still running, so that failures can be reported
	private class FetchStep extends UpdateStepAdapter {

		private volatile Download download; // null, as long as the progress is unknown

		@Override
		public String description() {
			return Localization.get().getString("org.cryptomator.macos.update.brew.downloading");
		}

		@Override
		public double preparationProgress() {
			var download = this.download;
			return download == null ? -1.0 : download.progress();
		}

		@Override
		public UpdateStep call() throws IOException, InterruptedException {
			try {
				download = locateDownload();
			} catch (IOException | RuntimeException e) {
				LOG.warn("Unable to determine download progress.", e); // brew doesn't report any progress itself, but the download doesn't depend on it
			}
			var args = List.of("fetch", "--cask", CASK);
			var result = runBrew(FETCH_TIMEOUT, args);
			if (result.exitCode() != 0) {
				throw failed(args, result);
			}
			return UpdateStep.of(Localization.get().getString("org.cryptomator.macos.update.brew.restarting"), HomebrewUpdateMechanism.this::restart);
		}
	}

	// the file Homebrew downloads the cask's artifact to and its expected size
	record Download(Path cachedFile, long totalSize) {

		// Mirrors Homebrew's own progress calculation, which isn't exposed by brew: Size of the partial or completed download in relation to its expected size.
		// Yields -1.0 (indeterminate), if the download didn't start yet.
		double progress() {
			var partialFile = cachedFile.resolveSibling(cachedFile.getFileName() + ".incomplete");
			long fetched;
			try {
				fetched = Files.size(Files.exists(partialFile) ? partialFile : cachedFile);
			} catch (IOException _) {
				return -1.0;
			}
			return Math.min(1.0, (double) fetched / totalSize);
		}
	}

	private Download locateDownload() throws IOException, InterruptedException {
		var infoArgs = List.of("info", "--cask", "--json=v2", CASK);
		var info = runBrew(LOOKUP_TIMEOUT, infoArgs);
		var cacheArgs = List.of("--cache", "--cask", CASK);
		var cache = runBrew(LOOKUP_TIMEOUT, cacheArgs);
		if (info.exitCode() != 0 || cache.exitCode() != 0 || cache.stdout().isBlank()) {
			throw new IOException("Failed to look up download of cask " + CASK);
		}
		var url = MAPPER.readValue(info.stdout(), InfoResponse.class).casks().stream() //
				.map(CaskInfo::url) //
				.filter(Objects::nonNull) //
				.findFirst() //
				.orElseThrow(() -> new IOException("Unknown download URL of cask " + CASK));
		long totalSize = contentLength(URI.create(url));
		if (totalSize <= 0) {
			throw new IOException("Unknown size of " + url);
		}
		return new Download(Path.of(cache.stdout().strip()), totalSize);
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record InfoResponse(@JsonProperty("casks") List<CaskInfo> casks) {

		InfoResponse {
			casks = casks == null ? List.of() : casks;
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record CaskInfo(@JsonProperty("url") String url) {}

	/**
	 * Determines the size of a download without downloading it.
	 *
	 * @param uri The URI of the file to download.
	 * @return The size of the file in bytes.
	 * @throws IOException If the size could not be determined.
	 * @throws InterruptedException If interrupted while waiting for the response.
	 */
	// visible for testing
	long contentLength(URI uri) throws IOException, InterruptedException {
		try (var httpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(LOOKUP_TIMEOUT).build()) {
			var request = HttpRequest.newBuilder(uri).HEAD().timeout(LOOKUP_TIMEOUT).build();
			var response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
			if (response.statusCode() != 200) {
				throw new IOException("Unexpected response status " + response.statusCode() + " for " + uri);
			}
			return response.headers().firstValueAsLong("Content-Length").orElseThrow(() -> new IOException("Unknown size of " + uri));
		}
	}

	private UpdateStep restart() throws IOException {
		var workDir = Files.createTempDirectory("cryptomator-update");
		var env = new HashMap<>(BREW_ENV);
		env.put("BREW", brew.toString());
		// Homebrew replaces the app bundle without quitting the app, therefore the upgrade needs to wait until we exited.
		// If the upgrade fails, Homebrew restores the previous version, which gets opened instead.
		String installCommands = """
				"${BREW}" upgrade --cask cryptomator < /dev/null
				""";
		LOG.info("Restarting to apply update via Homebrew in {} now...", workDir);
		AppBundle.replaceAfterExit(workDir, appBundle, installCommands, env);
		return UpdateStep.EXIT;
	}

	// the outcome of a completed brew command
	record BrewResult(int exitCode, String stdout, String stderr) {}

	private static IOException failed(List<String> args, BrewResult result) {
		LOG.error("brew {} failed, exit code: {}, output: {}", args.getFirst(), result.exitCode(), result.stderr());
		return new IOException("brew " + args.getFirst() + " failed, exit code: " + result.exitCode());
	}

	/**
	 * Runs {@code brew} and waits for it to complete.
	 *
	 * @param timeout The maximum time to wait for the command to complete.
	 * @param args The arguments to pass to {@code brew}.
	 * @return The exit code and output of the command. It is up to the caller to interpret a non-zero exit code.
	 * @throws IOException If the command could not be started or timed out.
	 * @throws InterruptedException If interrupted while waiting for the command to complete. The command is terminated in this case.
	 */
	// visible for testing
	BrewResult runBrew(Duration timeout, List<String> args) throws IOException, InterruptedException {
		if (brew == null) {
			throw new IOException("Cryptomator has not been installed via Homebrew.");
		}
		// redirect output to files, as nobody would drain the pipes while waiting for the process to exit:
		var stdout = Files.createTempFile("cryptomator-brew", ".out");
		var stderr = Files.createTempFile("cryptomator-brew", ".err");
		try {
			var processBuilder = new ProcessBuilder(Stream.concat(Stream.of(brew.toString()), args.stream()).toList());
			processBuilder.environment().putAll(BREW_ENV);
			processBuilder.redirectOutput(stdout.toFile());
			processBuilder.redirectError(stderr.toFile());
			Process p = processBuilder.start();
			try {
				p.getOutputStream().close(); // nothing to enter, make prompts fail instead of blocking
				if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
					throw new IOException("brew " + args.getFirst() + " timed out.");
				}
				return new BrewResult(p.exitValue(), Files.readString(stdout), Files.readString(stderr));
			} finally {
				if (p.isAlive()) { // timed out or interrupted
					p.descendants().forEach(ProcessHandle::destroy);
					p.destroy();
				}
			}
		} finally {
			Files.deleteIfExists(stdout);
			Files.deleteIfExists(stderr);
		}
	}

}
