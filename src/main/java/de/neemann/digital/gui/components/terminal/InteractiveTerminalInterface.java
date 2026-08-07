/*
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */

package de.neemann.digital.gui.components.terminal;

/**
 * Combined interface for a unified interactive terminal.
 */
public interface InteractiveTerminalInterface {

    /**
     * Adds a char to the terminal screen.
     * @param value the character to print
     */
    void addChar(char value);

    /**
     * @return a char from the keyboard buffer, or 0 if no char is available.
     * Does not remove the char.
     */
    int getChar();

    /**
     * Removes the first char from the keyboard buffer.
     */
    void deleteFirstChar();
}
