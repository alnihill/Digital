/*
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.core.extern;

import de.neemann.digital.core.element.Keys;
import de.neemann.digital.gui.Settings;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Starts the configured OpenOCD executable.
 */
public class ApplicationOpenOCD {

    /**
     * Starts OpenOCD with the supplied command line arguments.
     *
     * @param arguments OpenOCD command line arguments, excluding the executable
     * @return the started OpenOCD process
     * @throws IOException if the configured executable cannot be started
     */
    public Process start(List<String> arguments) throws IOException {
        File executable = Settings.getInstance().get(Keys.SETTINGS_OPENOCD_PATH);
        List<String> command = new ArrayList<>(arguments.size() + 1);
        command.add(executable.getPath());
        command.addAll(arguments);

        return new ProcessBuilder(command).inheritIO().start();
    }
}
