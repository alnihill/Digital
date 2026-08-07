/*
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */

package de.neemann.digital.gui.components.terminal;

import de.neemann.digital.core.Node;
import de.neemann.digital.core.NodeException;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.ObservableValues;
import de.neemann.digital.core.element.Element;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.ElementTypeDescription;
import de.neemann.digital.core.element.Keys;

import static de.neemann.digital.core.element.PinInfo.input;

/**
 * Component which represents a unified text terminal and keyboard.
 */
public class InteractiveTerminal extends Node implements Element {

    /**
     * The interactive terminal description
     */
    public static final ElementTypeDescription DESCRIPTION
            = new ElementTypeDescription(InteractiveTerminal.class,
            input("in"),
            input("we"),
            input("re"),
            input("C").setClock())
            .addAttribute(Keys.TERM_WIDTH)
            .addAttribute(Keys.TERM_HEIGHT)
            .addAttribute(Keys.ROTATE)
            .addAttribute(Keys.LABEL);

    private final ElementAttributes attr;
    private final String label;
    private InteractiveTerminalInterface terminal;

    private ObservableValue din;
    private ObservableValue we;
    private ObservableValue re;
    private ObservableValue clock;

    private final ObservableValue out;
    private final ObservableValue keyAvail;

    private boolean lastClock;
    private boolean readEnableVal;

    /**
     * Creates a new terminal instance
     *
     * @param attributes the attributes
     */
    public InteractiveTerminal(ElementAttributes attributes) {
        super(true);
        attr = attributes;
        label = attributes.getLabel();

        out = new ObservableValue("out", 16).setToHighZ().setPinDescription(DESCRIPTION);
        keyAvail = new ObservableValue("av", 1).setPinDescription(DESCRIPTION);
    }

    @Override
    public void setInputs(ObservableValues inputs) throws NodeException {
        din = inputs.get(0);
        we = inputs.get(1).addObserverToValue(this).checkBits(1, this);
        re = inputs.get(2).addObserverToValue(this).checkBits(1, this);
        clock = inputs.get(3).addObserverToValue(this).checkBits(1, this);
    }

    @Override
    public ObservableValues getOutputs() {
        return new ObservableValues(out, keyAvail);
    }

    @Override
    public void readInputs() throws NodeException {
        boolean clockVal = clock.getBool();
        readEnableVal = re.getBool();

        if (clockVal && !lastClock) {
            if (we.getBool()) {
                long value = din.getValue();
                if (value != 0) {
                    if (terminal == null) initTerminal();
                    terminal.addChar((char) value);
                }
            }

            if (readEnableVal && terminal != null) {
                terminal.deleteFirstChar();
            }
        }
        lastClock = clockVal;
    }

    @Override
    public void writeOutputs() throws NodeException {
        if (terminal != null) {
            if (readEnableVal)
                out.setValue(terminal.getChar());
            else
                out.setToHighZ();
            keyAvail.setBool(terminal.getChar() != 0);
        } else {
            if (readEnableVal)
                out.setValue(0);
            else
                out.setToHighZ();
            keyAvail.setBool(false);
        }
    }

    private void initTerminal() {
        if (getModel().runningInMainFrame()) {
            terminal = InteractiveTerminalDialog.getTerminal(getModel(), attr, this);
        } else {
            terminal = new InteractiveTerminalInterface() {
                @Override public void addChar(char value) {
                    System.out.print(value);
                }
                @Override public int getChar() {
                    return 0;
                }
                @Override public void deleteFirstChar() {}
            };
        }
    }

    /**
     * @return the terminal label
     */
    public String getLabel() {
        return label;
    }
}
