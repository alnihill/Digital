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

    /**
     * Appends custom OpenOCD commands to a command argument list as individual "-c" arguments.
     *
     * @param commandList    the list of command arguments to append to
     * @param customCommands the string containing one or more custom commands separated by newlines
     */
    public static void appendCustomCommands(List<String> commandList, String customCommands) {
        if (customCommands == null || customCommands.trim().isEmpty()) {
            return;
        }
        for (String line : customCommands.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith("-c ") || trimmed.startsWith("-c\t")) {
                trimmed = trimmed.substring(3).trim();
            }
            if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2) {
                trimmed = trimmed.substring(1, trimmed.length() - 1);
            }
            if (!trimmed.isEmpty()) {
                commandList.add("-c");
                commandList.add(trimmed);
            }
        }
    }
}
