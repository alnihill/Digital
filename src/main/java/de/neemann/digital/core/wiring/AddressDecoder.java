/*
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.core.wiring;

import de.neemann.digital.core.Bits;
import de.neemann.digital.core.Model;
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
import de.neemann.digital.core.element.PinInfo;
import de.neemann.digital.core.stats.Countable;
import de.neemann.digital.lang.Lang;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static de.neemann.digital.core.element.PinInfo.input;

/**
 * The AddressDecoder decodes a memory or I/O address into one-hot select signals
 * based on a user-configurable set of rules (exact values, ranges, comparisons, bitmasks, and default wildcard).
 */
public class AddressDecoder extends Node implements Element, Countable {

    /**
     * The description of the AddressDecoder
     */
    public static final ElementTypeDescription DESCRIPTION = new ElementTypeDescription(AddressDecoder.class) {
        @Override
        public PinDescriptions getInputDescription(ElementAttributes elementAttributes) {
            return new PinDescriptions(input("addr", Lang.get("elem_AddressDecoder_pin_addr")));
        }

        @Override
        public PinDescriptions getOutputDescriptions(ElementAttributes elementAttributes) {
            List<Rule> rules = parseRules(elementAttributes.get(Keys.ADDRESS_DECODER_RULES));
            PinDescription[] pins = new PinDescription[rules.size()];
            for (int i = 0; i < rules.size(); i++) {
                pins[i] = new PinInfo(rules.get(i).getName(), Lang.get("elem_AddressDecoder_output", rules.get(i).getName()), PinDescription.Direction.output);
            }
            return new PinDescriptions(pins);
        }
    }
            .addAttribute(Keys.ROTATE)
            .addAttribute(Keys.BITS)
            .addAttribute(Keys.ADDR_DEC_WIDTH)
            .addAttribute(Keys.ADDRESS_DECODER_RULES)
            .addAttribute(Keys.LABEL)
            .setShortName("Dec");

    private final int bits;
    private final List<Rule> rules;
    private final Rule[] rulesArray;
    private final ObservableValues outputs;
    private final ObservableValue[] outputArray;
    private ObservableValue addrInput;
    private long currentAddr;
    private int lastMatchedIndex = -1;

    /**
     * Creates a new instance
     *
     * @param attributes the element attributes
     */
    public AddressDecoder(ElementAttributes attributes) {
        this.bits = attributes.get(Keys.BITS);
        this.rules = parseRules(attributes.get(Keys.ADDRESS_DECODER_RULES));
        this.rulesArray = rules.toArray(new Rule[0]);
        ArrayList<ObservableValue> outs = new ArrayList<>(rules.size());
        for (Rule r : rules) {
            outs.add(new ObservableValue(r.getName(), 1).setValue(0).setDescription(Lang.get("elem_AddressDecoder_output", r.getName())));
        }
        this.outputs = new ObservableValues(outs);
        this.outputArray = outs.toArray(new ObservableValue[0]);
    }

    @Override
    public void init(Model model) {
        lastMatchedIndex = -1;
    }

    @Override
    public ObservableValues getOutputs() {
        return outputs;
    }

    @Override
    public void readInputs() throws NodeException {
        currentAddr = addrInput.getValue();
    }

    @Override
    public void writeOutputs() throws NodeException {
        int matched = -1;
        for (int i = 0; i < rulesArray.length; i++) {
            if (rulesArray[i].matches(currentAddr)) {
                matched = i;
                break;
            }
        }

        if (matched != lastMatchedIndex) {
            if (lastMatchedIndex >= 0 && lastMatchedIndex < outputArray.length) {
                outputArray[lastMatchedIndex].setValue(0);
            }
            if (matched >= 0 && matched < outputArray.length) {
                outputArray[matched].setValue(1);
            }
            lastMatchedIndex = matched;
        }
    }

    @Override
    public void setInputs(ObservableValues inputs) throws NodeException {
        addrInput = inputs.get(0).addObserverToValue(this).checkBits(bits, this);
    }

    @Override
    public int getDataBits() {
        return 1;
    }

    @Override
    public int getAddrBits() {
        return bits;
    }

    /**
     * @return unmodifiable list of parsed rules
     */
    public List<Rule> getRules() {
        return Collections.unmodifiableList(rules);
    }

    /**
     * Parses the rules from a multiline string.
     *
     * @param ruleText the rules text
     * @return list of parsed rules
     */
    public static List<Rule> parseRules(String ruleText) {
        List<Rule> list = new ArrayList<>();
        if (ruleText == null) {
            return list;
        }

        String[] lines = ruleText.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//") || trimmed.startsWith(";")) {
                continue;
            }
            int colonIndex = trimmed.indexOf(':');
            if (colonIndex < 0) {
                colonIndex = trimmed.indexOf('=');
            }
            if (colonIndex < 0) {
                continue;
            }

            String pattern = trimmed.substring(0, colonIndex).trim();
            String name = trimmed.substring(colonIndex + 1).trim();
            if (name.isEmpty()) {
                continue;
            }

            try {
                if (pattern.equals("*") || pattern.equalsIgnoreCase("default") || pattern.equalsIgnoreCase("else")) {
                    list.add(new WildcardRule(name));
                } else if (pattern.startsWith(">=")) {
                    long val = Bits.decode(pattern.substring(2).trim());
                    list.add(new ComparisonRule(name, val, ComparisonRule.Op.GREATER_EQUAL));
                } else if (pattern.startsWith(">")) {
                    long val = Bits.decode(pattern.substring(1).trim());
                    list.add(new ComparisonRule(name, val, ComparisonRule.Op.GREATER));
                } else if (pattern.startsWith("<=")) {
                    long val = Bits.decode(pattern.substring(2).trim());
                    list.add(new ComparisonRule(name, val, ComparisonRule.Op.LESS_EQUAL));
                } else if (pattern.startsWith("<")) {
                    long val = Bits.decode(pattern.substring(1).trim());
                    list.add(new ComparisonRule(name, val, ComparisonRule.Op.LESS));
                } else if (pattern.contains("..")) {
                    String[] rangeParts = pattern.split("\\.\\.");
                    if (rangeParts.length == 2) {
                        String startStr = rangeParts[0].trim();
                        String endPart = rangeParts[1].trim();
                        long step = 1;
                        String endStr = endPart;
                        if (endPart.contains("/")) {
                            String[] stepParts = endPart.split("/");
                            endStr = stepParts[0].trim();
                            step = Bits.decode(stepParts[1].trim());
                            if (step <= 0) {
                                step = 1;
                            }
                        }
                        long start = Bits.decode(startStr);
                        long end = Bits.decode(endStr);
                        if (start > end) {
                            long tmp = start;
                            start = end;
                            end = tmp;
                        }
                        if (endPart.contains("/") && step > 0) {
                            int idx = 0;
                            for (long addr = start; addr <= end; addr += step) {
                                list.add(new ExactRule(name + idx, addr));
                                idx++;
                            }
                        } else {
                            list.add(new RangeRule(name, start, end));
                        }
                    }
                } else if (pattern.contains("&") || (pattern.contains("/") && !pattern.startsWith("/"))) {
                    String[] maskParts = pattern.split("[&/]");
                    if (maskParts.length == 2) {
                        long val = Bits.decode(maskParts[0].trim());
                        long mask = Bits.decode(maskParts[1].trim());
                        list.add(new MaskRule(name, val, mask));
                    }
                } else {
                    long val = Bits.decode(pattern);
                    list.add(new ExactRule(name, val));
                }
            } catch (Exception e) {
                // Ignore malformed rule lines
            }
        }
        return list;
    }

    /**
     * Interface for an address matching rule
     */
    public interface Rule {
        /**
         * @return the name of the output signal
         */
        String getName();

        /**
         * Checks if the given address matches this rule
         *
         * @param addr the address
         * @return true if matching
         */
        boolean matches(long addr);
    }

    /**
     * Matches an exact address value
     */
    public static class ExactRule implements Rule {
        private final String name;
        private final long value;

        /**
         * Creates a new instance
         *
         * @param name  output name
         * @param value address value
         */
        public ExactRule(String name, long value) {
            this.name = name;
            this.value = value;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean matches(long addr) {
            return addr == value;
        }
    }

    /**
     * Matches an inclusive address range [start, end]
     */
    public static class RangeRule implements Rule {
        private final String name;
        private final long start;
        private final long end;

        /**
         * Creates a new instance
         *
         * @param name  output name
         * @param start range start
         * @param end   range end
         */
        public RangeRule(String name, long start, long end) {
            this.name = name;
            this.start = start;
            this.end = end;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean matches(long addr) {
            return Long.compareUnsigned(addr, start) >= 0 && Long.compareUnsigned(addr, end) <= 0;
        }
    }

    /**
     * Matches relational comparisons (&gt;, &gt;=, &lt;, &lt;=)
     */
    public static class ComparisonRule implements Rule {
        /**
         * The comparison operation
         */
        public enum Op {
            /** Greater than */
            GREATER,
            /** Greater than or equal */
            GREATER_EQUAL,
            /** Less than */
            LESS,
            /** Less than or equal */
            LESS_EQUAL
        }

        private final String name;
        private final long value;
        private final Op op;

        /**
         * Creates a new comparison rule
         *
         * @param name  output name
         * @param value value to compare
         * @param op    operator
         */
        public ComparisonRule(String name, long value, Op op) {
            this.name = name;
            this.value = value;
            this.op = op;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean matches(long addr) {
            switch (op) {
                case GREATER:
                    return Long.compareUnsigned(addr, value) > 0;
                case GREATER_EQUAL:
                    return Long.compareUnsigned(addr, value) >= 0;
                case LESS:
                    return Long.compareUnsigned(addr, value) < 0;
                case LESS_EQUAL:
                    return Long.compareUnsigned(addr, value) <= 0;
                default:
                    return false;
            }
        }
    }

    /**
     * Matches an address against a bitmask: (addr &amp; mask) == value
     */
    public static class MaskRule implements Rule {
        private final String name;
        private final long value;
        private final long mask;

        /**
         * Creates a new mask rule
         *
         * @param name  output name
         * @param value expected value after masking
         * @param mask  bitmask
         */
        public MaskRule(String name, long value, long mask) {
            this.name = name;
            this.value = value & mask;
            this.mask = mask;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean matches(long addr) {
            return (addr & mask) == value;
        }
    }

    /**
     * Wildcard / fallback rule matching any address
     */
    public static class WildcardRule implements Rule {
        private final String name;

        /**
         * Creates a new wildcard rule
         *
         * @param name output name
         */
        public WildcardRule(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean matches(long addr) {
            return true;
        }
    }
}
