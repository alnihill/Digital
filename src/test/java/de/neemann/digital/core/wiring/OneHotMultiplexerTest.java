/*
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.core.wiring;

import de.neemann.digital.TestExecuter;
import de.neemann.digital.core.Model;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.Pins;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.shapes.GenericShape;
import de.neemann.digital.draw.shapes.Shape;
import de.neemann.digital.draw.shapes.ShapeFactory;
import junit.framework.TestCase;

import static de.neemann.digital.core.ObservableValues.ovs;

public class OneHotMultiplexerTest extends TestCase {

    public void testOneHotSelection() throws Exception {
        Model model = new Model();
        ObservableValue sel0 = new ObservableValue("sel_0", 1);
        ObservableValue sel1 = new ObservableValue("sel_1", 1);
        ObservableValue sel2 = new ObservableValue("sel_2", 1);
        ObservableValue sel3 = new ObservableValue("sel_3", 1);

        ObservableValue in0 = new ObservableValue("in_0", 32);
        ObservableValue in1 = new ObservableValue("in_1", 32);
        ObservableValue in2 = new ObservableValue("in_2", 32);
        ObservableValue in3 = new ObservableValue("in_3", 32);

        OneHotMultiplexer mux = model.add(new OneHotMultiplexer(
                new ElementAttributes()
                        .set(Keys.BITS, 32)
                        .set(Keys.INPUT_COUNT, 4)));

        mux.setInputs(ovs(sel0, sel1, sel2, sel3, in0, in1, in2, in3));

        TestExecuter te = new TestExecuter(model)
                .setInputs(sel0, sel1, sel2, sel3, in0, in1, in2, in3)
                .setOutputs(mux.getOutputs());

        long d0 = 0xAAAA5555L;
        long d1 = 0x12345678L;
        long d2 = 0xCAFEBABEL;
        long d3 = 0xDEADBEEFL;

        // None active -> default 0
        te.check(0, 0, 0, 0, d0, d1, d2, d3, 0);
        // Select channel 0
        te.check(1, 0, 0, 0, d0, d1, d2, d3, d0);
        // Select channel 1
        te.check(0, 1, 0, 0, d0, d1, d2, d3, d1);
        // Select channel 2
        te.check(0, 0, 1, 0, d0, d1, d2, d3, d2);
        // Select channel 3
        te.check(0, 0, 0, 1, d0, d1, d2, d3, d3);
        // Multiple active -> bitwise OR (SOP behavior)
        te.check(1, 1, 0, 0, d0, d1, d2, d3, d0 | d1);
    }

    public void testCustomDefaultValue() throws Exception {
        Model model = new Model();
        ObservableValue sel0 = new ObservableValue("sel_0", 1);
        ObservableValue sel1 = new ObservableValue("sel_1", 1);
        ObservableValue in0 = new ObservableValue("in_0", 8);
        ObservableValue in1 = new ObservableValue("in_1", 8);

        OneHotMultiplexer mux = model.add(new OneHotMultiplexer(
                new ElementAttributes()
                        .set(Keys.BITS, 8)
                        .set(Keys.INPUT_COUNT, 2)
                        .set(Keys.DEFAULT, 0xFFL)));

        mux.setInputs(ovs(sel0, sel1, in0, in1));

        TestExecuter te = new TestExecuter(model)
                .setInputs(sel0, sel1, in0, in1)
                .setOutputs(mux.getOutputs());

        // None selected -> custom default 0xFF
        te.check(0, 0, 0x42, 0x99, 0xFF);
        // Select in0
        te.check(1, 0, 0x42, 0x99, 0x42);
        // Select in1
        te.check(0, 1, 0x42, 0x99, 0x99);
    }

    public void testShape() throws Exception {
        ElementLibrary lib = new ElementLibrary();
        ShapeFactory factory = new ShapeFactory(lib);

        ElementAttributes attr = new ElementAttributes()
                .set(Keys.BITS, 32)
                .set(Keys.INPUT_COUNT, 3);

        Shape shape = factory.getShape(OneHotMultiplexer.DESCRIPTION.getName(), attr);
        assertTrue(shape instanceof GenericShape);
        Pins pins = shape.getPins();

        // 3 sel inputs + 3 data inputs + 1 output = 7 pins
        assertEquals(7, pins.size());
    }
}
