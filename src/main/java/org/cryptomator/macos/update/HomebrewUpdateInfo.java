package org.cryptomator.macos.update;

import org.cryptomator.integrations.update.UpdateInfo;
import org.cryptomator.integrations.update.UpdateMechanism;

public record HomebrewUpdateInfo(String version, UpdateMechanism<HomebrewUpdateInfo> updateMechanism) implements UpdateInfo<HomebrewUpdateInfo> {
}
