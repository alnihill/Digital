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
import de.neemann.digital.core.element.PinDescription;
import de.neemann.digital.core.element.PinDescriptions;
import junit.framework.TestCase;

import java.util.List;

public class AddressDecoderTest extends TestCase {

    public void testUserScenario() throws Exception {
        String rules = "0x418 : data0\n"
                + "0x10000 : terminal\n"
                + "0x10004..0x10020/4 : progbuf\n"
                + ">0x3FFFFFF : filemap\n"
                + "* : ram";

        ElementAttributes attr = new ElementAttributes()
                .set(Keys.BITS, 32)
                .set(Keys.ADDRESS_DECODER_RULES, rules);

        PinDescriptions outputPins = AddressDecoder.DESCRIPTION.getOutputDescriptions(attr);
        assertEquals(12, outputPins.size());
        assertEquals("data0", outputPins.get(0).getName());
        assertEquals("terminal", outputPins.get(1).getName());
        assertEquals("progbuf0", outputPins.get(2).getName());
        assertEquals("progbuf1", outputPins.get(3).getName());
        assertEquals("progbuf2", outputPins.get(4).getName());
        assertEquals("progbuf3", outputPins.get(5).getName());
        assertEquals("progbuf4", outputPins.get(6).getName());
        assertEquals("progbuf5", outputPins.get(7).getName());
        assertEquals("progbuf6", outputPins.get(8).getName());
        assertEquals("progbuf7", outputPins.get(9).getName());
        assertEquals("filemap", outputPins.get(10).getName());
        assertEquals("ram", outputPins.get(11).getName());

        Model model = new Model();
        ObservableValue addr = new ObservableValue("addr", 32);
        AddressDecoder decoder = model.add(new AddressDecoder(attr));
        decoder.setInputs(addr.asList());

        TestExecuter te = new TestExecuter(model).setInputs(addr).setOutputs(decoder.getOutputs());

        // Test 0x0 -> ram (default)
        te.check(0x0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1);

        // Test 0x418 -> data0
        te.check(0x418, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

        // Test 0x10000 -> terminal
        te.check(0x10000, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

        // Test progbuf0..7
        te.check(0x10004, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        te.check(0x10008, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0);
        te.check(0x1000C, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0);
        te.check(0x10010, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0);
        te.check(0x10014, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0);
        te.check(0x10018, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0);
        te.check(0x1001C, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0);
        te.check(0x10020, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0);

        // Test unaligned / between progbufs (e.g. 0x10005) -> ram (default)
        te.check(0x10005, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1);

        // Test > 0x3FFFFFF (e.g. 0x4000000, 0x80000000) -> filemap
        te.check(0x04000000, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0);
        te.check(0x80000000L, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0);

        // Test 0x3FFFFFF -> ram (default since not > 0x3FFFFFF)
        te.check(0x03FFFFFF, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1);
    }

    public void testRangeAndComparisonRules() throws Exception {
        String rules = "# Comment\n"
                + "< 0x100 : zero_page\n"
                + "0x100..0x1ff : stack\n"
                + "0x200/0xff00 : io_block\n"
                + ">= 0x8000 : rom\n"
                + "default : ram\n";

        ElementAttributes attr = new ElementAttributes()
                .set(Keys.BITS, 16)
                .set(Keys.ADDRESS_DECODER_RULES, rules);

        Model model = new Model();
        ObservableValue addr = new ObservableValue("addr", 16);
        AddressDecoder decoder = model.add(new AddressDecoder(attr));
        decoder.setInputs(addr.asList());

        TestExecuter te = new TestExecuter(model).setInputs(addr).setOutputs(decoder.getOutputs());

        // < 0x100
        te.check(0x0050, 1, 0, 0, 0, 0);
        // 0x100..0x1ff
        te.check(0x0150, 0, 1, 0, 0, 0);
        // 0x200/0xff00 (e.g. 0x0280)
        te.check(0x0280, 0, 0, 1, 0, 0);
        // default (e.g. 0x0300)
        te.check(0x0300, 0, 0, 0, 0, 1);
        // >= 0x8000
        te.check(0x8000, 0, 0, 0, 1, 0);
        te.check(0xFFFF, 0, 0, 0, 1, 0);
    }

    public void testShapeWidth() throws Exception {
        de.neemann.digital.draw.library.ElementLibrary lib = new de.neemann.digital.draw.library.ElementLibrary();
        de.neemann.digital.draw.shapes.ShapeFactory factory = new de.neemann.digital.draw.shapes.ShapeFactory(lib);

        // Default attributes -> width is 5 (pins output x = 5 * 20 = 100)
        ElementAttributes attrDefault = new ElementAttributes();
        assertEquals(5, (int) attrDefault.get(Keys.ADDR_DEC_WIDTH));
        de.neemann.digital.draw.shapes.Shape shapeDefault = factory.getShape(AddressDecoder.DESCRIPTION.getName(), attrDefault);
        assertTrue(shapeDefault instanceof de.neemann.digital.draw.shapes.GenericShape);
        de.neemann.digital.draw.elements.Pins pinsDefault = shapeDefault.getPins();
        assertEquals(0, pinsDefault.get(0).getPos().x);
        assertEquals(5 * de.neemann.digital.draw.shapes.GenericShape.SIZE, pinsDefault.get(1).getPos().x);

        // Shrink width to 2 (pins output x = 2 * 20 = 40)
        de.neemann.digital.draw.shapes.Shape shapeShrunk = factory.getShape(AddressDecoder.DESCRIPTION.getName(), new ElementAttributes().set(Keys.ADDR_DEC_WIDTH, 2));
        de.neemann.digital.draw.elements.Pins pinsShrunk = shapeShrunk.getPins();
        assertEquals(0, pinsShrunk.get(0).getPos().x);
        assertEquals(2 * de.neemann.digital.draw.shapes.GenericShape.SIZE, pinsShrunk.get(1).getPos().x);

        // Custom width -> 7 (pins output x = 7 * 20 = 140)
        de.neemann.digital.draw.shapes.Shape shapeCustom = factory.getShape(AddressDecoder.DESCRIPTION.getName(), new ElementAttributes().set(Keys.ADDR_DEC_WIDTH, 7));
        de.neemann.digital.draw.elements.Pins pinsCustom = shapeCustom.getPins();
        assertEquals(0, pinsCustom.get(0).getPos().x);
        assertEquals(7 * de.neemann.digital.draw.shapes.GenericShape.SIZE, pinsCustom.get(1).getPos().x);
    }
}
