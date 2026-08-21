/*
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.core.wiring;

import de.neemann.digital.core.Node;
import de.neemann.digital.core.NodeException;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.ObservableValues;
import de.neemann.digital.core.element.Element;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.ElementTypeDescription;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.element.PinDescription;
import de.neemann.digital.core.element.PinDescriptions;
import de.neemann.digital.core.stats.Countable;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.lang.Lang;

import static de.neemann.digital.core.element.PinInfo.input;

/**
 * A one-hot multiplexer / selector.
 * Allows selecting from N data inputs using N one-hot select lines (SOP multiplexer).
 */
public class OneHotMultiplexer extends Node implements Element, Countable {

    /**
     * Description of the OneHotMultiplexer
     */
    public static final ElementTypeDescription DESCRIPTION = new ElementTypeDescription(OneHotMultiplexer.class) {
        @Override
        public PinDescriptions getInputDescription(ElementAttributes elementAttributes) {
            int count = elementAttributes.get(Keys.INPUT_COUNT);
            PinDescription[] names = new PinDescription[count * 2];
            for (int i = 0; i < count; i++) {
                names[i] = input("sel_" + i, Lang.get("elem_OneHotMultiplexer_pin_sel", i));
            }
            for (int i = 0; i < count; i++) {
                names[count + i] = input("in_" + i, Lang.get("elem_OneHotMultiplexer_input", i));
            }
            return new PinDescriptions(names);
        }
    }
            .addAttribute(Keys.ROTATE)
            .addAttribute(Keys.BITS)
            .addAttribute(Keys.INPUT_COUNT)
            .addAttribute(Keys.DEFAULT)
            .addAttribute(Keys.INVERTER_CONFIG)
            .addAttribute(Keys.LABEL)
            .setShortName("OHMux");

    private final int bits;
    private final int inputCount;
    private final long defaultValue;
    private final ObservableValue output;
    private final ObservableValues outputs;
    private ObservableValue[] selectors;
    private ObservableValue[] dataInputs;
    private long selectedValue;

    /**
     * Creates a new instance
     *
     * @param attributes the element attributes
     */
    public OneHotMultiplexer(ElementAttributes attributes) {
        this.bits = attributes.get(Keys.BITS);
        this.inputCount = attributes.get(Keys.INPUT_COUNT);
        this.defaultValue = attributes.get(Keys.DEFAULT);
        this.output = new ObservableValue("out", bits)
                .setDescription(Lang.get("elem_OneHotMultiplexer_output"))
                .setPinDescription(DESCRIPTION);
        this.outputs = new ObservableValues(output);
    }

    @Override
    public ObservableValues getOutputs() throws PinException {
        return outputs;
    }

    @Override
    public void readInputs() throws NodeException {
        int active = -1;
        int activeCount = 0;
        for (int i = 0; i < inputCount; i++) {
            if (selectors[i].getBool()) {
                active = i;
                activeCount++;
            }
        }

        if (activeCount == 1) {
            selectedValue = dataInputs[active].getValue();
        } else if (activeCount == 0) {
            selectedValue = defaultValue;
        } else {
            // Multiple active select lines: bitwise OR (SOP behavior)
            long val = 0;
            for (int i = 0; i < inputCount; i++) {
                if (selectors[i].getBool()) {
                    val |= dataInputs[i].getValue();
                }
            }
            selectedValue = val;
        }
    }

    @Override
    public void writeOutputs() throws NodeException {
        output.setValue(selectedValue);
    }

    @Override
    public void setInputs(ObservableValues inputs) throws NodeException {
        selectors = new ObservableValue[inputCount];
        dataInputs = new ObservableValue[inputCount];
        for (int i = 0; i < inputCount; i++) {
            selectors[i] = inputs.get(i).addObserverToValue(this).checkBits(1, this, i);
        }
        for (int i = 0; i < inputCount; i++) {
            dataInputs[i] = inputs.get(inputCount + i).addObserverToValue(this).checkBits(bits, this, inputCount + i);
        }
    }

    @Override
    public int getDataBits() {
        return bits;
    }

    @Override
    public int getInputsCount() {
        return inputCount;
    }
}
