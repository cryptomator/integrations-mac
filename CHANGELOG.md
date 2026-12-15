# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

The changelog starts with version 1.4.1.
Changes to prior versions can be found on the [Github release page](https://github.com/cryptomator/integrations-mac/releases).

## [Unreleased](https://github.com/cryptomator/integrations-mac/compare/1.8.0...HEAD)

### Fixed
* Keychain access no longer requires unlocking keychains other than the user's default keychain


## [1.8.0](https://github.com/cryptomator/integrations-mac/releases/tag/1.8.0) - 2026-12-15

### Added
+ Homebrew Update Mechanism for installations via the `cryptomator` cask ([#140](https://github.com/cryptomator/integrations-mac/pull/140))

### Changed
* New dependency `com.fasterxml.jackson.core:jackson-databind` 2.21.8 ([#140](https://github.com/cryptomator/integrations-mac/pull/140))
* Updated dependencies
  - `org.cryptomator:integrations-api` from 1.10.1 to 1.11.0


## [1.7.1](https://github.com/cryptomator/integrations-mac/releases/tag/1.7.1) - 2026-11-15
### Fixed
* Tray icon keeps its aspect ratio and matches the size of other menu bar items ([#136](https://github.com/cryptomator/integrations-mac/pull/136))


## [1.7.0](https://github.com/cryptomator/integrations-mac/releases/tag/1.7.0) - 2026-11-12
### Added
+ Native macOS implementation of the `TrayMenuController` API ([#135](https://github.com/cryptomator/integrations-mac/pull/135))

### Changed
* Display name of the DMG update mechanism is now "Download and install"
* Updated dependencies
  - `org.cryptomator:integrations-api` from 1.9.1 to 1.10.1


## [1.6.0](https://github.com/cryptomator/integrations-mac/releases/tag/1.6.0) - 2026-10-23
### Changed
* Touch ID keychain falls back to the device password when biometrics are unavailable ([#129](https://github.com/cryptomator/integrations-mac/pull/129))
* Loading a stored password reports errors, e.g. cancelled authentication, instead of reporting no stored password ([#129](https://github.com/cryptomator/integrations-mac/pull/129))
* Require macOS 11 ([#129](https://github.com/cryptomator/integrations-mac/pull/129))

### Removed
* Migration of keychain entries stored under the legacy service name `Cryptomator\0` ([#129](https://github.com/cryptomator/integrations-mac/pull/129))

### Fixed
* Touch ID keychain entries that were stored without authentication are now protected when loaded/saved ([#129](https://github.com/cryptomator/integrations-mac/pull/129))
* Possible out-of-bounds read when converting keychain service and account names ([#129](https://github.com/cryptomator/integrations-mac/pull/129))


## [1.5.1](https://github.com/cryptomator/integrations-mac/releases/tag/1.5.1) - 2026-10-06
### Added
+ Added translation for Lithuanian (lt) ([#111](https://github.com/cryptomator/integrations-mac/pull/111))

### Changed
* Updated dependencies
  - `org.cryptomator:integrations-api` from 1.8.0-beta1 to 1.9.1
  - `org.slf4j:slf4j-api` from 2.0.17 to 2.0.20


## [1.5.0](https://github.com/cryptomator/integrations-mac/releases/1.5.0)
### Added
+ DMG Update Mechanism ([#92](https://github.com/cryptomator/integrations-mac/pull/92))

### Changed
* Require JDK 25
* Pin GitHub action versions used in CI ([#97](https://github.com/cryptomator/integrations-mac/pull/97))

### Fixed
* OpenCmdRevealPathService opened two Finder windows when path parameter is a directory ([#109](https://github.com/cryptomator/integrations-mac/pull/109))


## [1.4.1](https://github.com/cryptomator/integrations-mac/releases/tag/1.4.1) - 2025-09-18
### Added
* Added translation for Ukrainian (uk). (#81)

### Changed
* Updated `org.cryptomator:integrations-api` from 1.6.0 to 1.7.0

### Fixed
* Guard NSStrings from being nil in native code. (#80)


