package org.cryptomator.macos.update;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;

/**
 * Locates and replaces the Cryptomator.app bundle that hosts the running application.
 */
final class AppBundle {

	private static final String BUNDLE_EXTENSION = ".app";
	private static final String LAUNCHER_DIR = BUNDLE_EXTENSION + "/Contents/MacOS/"; // the launcher of a bundle resides in <bundle>.app/Contents/MacOS/
	private static final Path DEFAULT_LOCATION = Path.of("/Applications/Cryptomator.app");

	private AppBundle() {
	}

	/**
	 * Determines the app bundle to update for the current process.
	 *
	 * @return The path of the app bundle the current process has been started from, or the default install location, if it is not running from within an app bundle.
	 */
	static Path current() {
		return ProcessHandle.current().info().command().map(AppBundle::locate).orElse(DEFAULT_LOCATION);
	}

	/**
	 * Determines the app bundle to update for the given executable.
	 *
	 * @param executablePath The path of an executable, e.g. {@code /Applications/Cryptomator.app/Contents/MacOS/Cryptomator}
	 * @return The path of the app bundle whose launcher the executable is, regardless of the bundle's name. The default install location {@code /Applications/Cryptomator.app}, if the executable is not the launcher of an app bundle.
	 */
	static Path locate(String executablePath) {
		int idx = executablePath.indexOf(LAUNCHER_DIR);
		if (idx <= 0) {
			return DEFAULT_LOCATION; // e.g. when started from an IDE
		} else {
			return Path.of(executablePath.substring(0, idx + BUNDLE_EXTENSION.length()));
		}
	}

	/**
	 * Schedules the given commands to run as soon as the current process has exited. Afterwards, the app bundle gets opened again.
	 * <p>
	 * The commands run detached from this process in {@code workDir}, their output is written to {@code install.log} within this directory.
	 *
	 * @param workDir A directory to store the install script and its log in, which also serves as working directory of the commands.
	 * @param installPath The path of the app bundle to open once the commands completed. Also available to the commands as {@code CRYPTOMATOR_INSTALL_PATH}.
	 * @param installCommands zsh commands replacing the app bundle at {@code installPath}.
	 * @param env Additional environment variables available to the commands.
	 * @throws IOException If the install script could not be written or started.
	 */
	static void replaceAfterExit(Path workDir, Path installPath, String installCommands, Map<String, String> env) throws IOException {
		String script = """
				while kill -0 ${CRYPTOMATOR_PID} 2> /dev/null; do sleep 0.2; done;
				""" //
				+ installCommands //
				+ """
				open "${CRYPTOMATOR_INSTALL_PATH}";
				""";
		Files.writeString(workDir.resolve("install.sh"), script, StandardCharsets.US_ASCII, StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW);
		var command = List.of("/bin/zsh", "-c", "/usr/bin/nohup zsh install.sh >install.log 2>&1 &");
		var processBuilder = new ProcessBuilder(command);
		processBuilder.directory(workDir.toFile());
		processBuilder.environment().putAll(env);
		processBuilder.environment().put("CRYPTOMATOR_PID", String.valueOf(ProcessHandle.current().pid()));
		processBuilder.environment().put("CRYPTOMATOR_INSTALL_PATH", installPath.toString());
		processBuilder.start();
	}

}
