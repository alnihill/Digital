/*
 * Copyright (c) 2016 Helmut Neemann
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.core.wiring;

import de.neemann.digital.core.*;
import de.neemann.digital.core.element.Element;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.ElementTypeDescription;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.lang.Lang;

/**
 */
public class Clock implements Element {

    /**
     * the clocks description
     */
    public static final ElementTypeDescription DESCRIPTION = new ElementTypeDescription("Clock", Clock.class)
            .addAttribute(Keys.ROTATE)
            .addAttribute(Keys.LABEL)
            .addAttribute(Keys.RUN_AT_REAL_TIME)
            .addAttribute(Keys.FREQUENCY)
            .addAttribute(Keys.PINNUMBER)
            .addAttribute(Keys.IN_OUT_SMALL)
            .supportsHDL();

    private final ObservableValue output;
    private final int frequency;
    private final String label;
    private final String clockPin;

    /**
     * Creates a new instance
     *
     * @param attributes the clocks attributes
     */
    public Clock(ElementAttributes attributes) {
        output = new ObservableValue("C", 1).setPinDescription(DESCRIPTION);
        if (attributes.get(Keys.RUN_AT_REAL_TIME)) {
            int f = attributes.get(Keys.FREQUENCY);
            if (f < 1) f = 1;
            frequency = f;
        } else
            frequency = 0;
        label = attributes.getLabel();
        clockPin = attributes.get(Keys.PINNUMBER);
    }

    @Override
    public void setInputs(ObservableValues inputs) throws NodeException {
        throw new NodeException(Lang.get("err_noInputsAvailable"));
    }

    @Override
    public ObservableValues getOutputs() {
        return output.asList();
    }

    @Override
    public void registerNodes(Model model) {
        model.addClock(this);
        model.addSignal(new Signal(label, output));
    }

    /**
     * @return the clock output value
     */
    public ObservableValue getClockOutput() {
        return output;
    }

    /**
     * @return the clocks frequency
     */
    public int getFrequency() {
        return frequency;
    }

    /**
     * @return the clocks label
     */
    public String getLabel() {
        return label;
    }

    /**
     * @return the clock pin
     */
    public String getClockPin() {
        return clockPin;
    }

    /**
     * Listener for clock frequency changes (e.g. from burst requests).
     */
    public interface FrequencyChangeListener {
        /**
         * Called when the effective frequency of the clock changes.
         *
         * @param newEffectiveFrequency the new effective frequency in Hz
         */
        void frequencyChanged(int newEffectiveFrequency);
    }

    private final java.util.HashMap<Object, Integer> burstRequests = new java.util.HashMap<>();
    private final java.util.ArrayList<FrequencyChangeListener> frequencyChangeListeners = new java.util.ArrayList<>();

    /**
     * @return true if this clock is configured to automatically pulse
     */
    public boolean isAutoPulse() {
        return frequency > 0;
    }

    /**
     * [Hack: Clock Burst]
     * Requests a temporary frequency burst on this clock.
     * The effective frequency will be the maximum of the configured base frequency and all active burst requests.
     * Only activates if the clock is configured to automatically pulse (frequency > 0).
     *
     * @param requester the object requesting the burst
     * @param burstFrequency the frequency in Hz to burst to
     * @return true if the burst was activated, false otherwise
     */
    public synchronized boolean requestBurst(Object requester, int burstFrequency) {
        if (!isAutoPulse())
            return false;
        if (burstFrequency < 1)
            burstFrequency = 1;
        burstRequests.put(requester, burstFrequency);
        notifyFrequencyChange();
        return true;
    }

    /**
     * [Hack: Clock Burst]
     * Releases a previously requested frequency burst on this clock.
     *
     * @param requester the object releasing the burst
     */
    public synchronized void releaseBurst(Object requester) {
        if (burstRequests.remove(requester) != null) {
            notifyFrequencyChange();
        }
    }

    /**
     * @return the effective frequency taking active [Hack] burst requests into account
     */
    public synchronized int getEffectiveFrequency() {
        if (!isAutoPulse() || burstRequests.isEmpty())
            return frequency;
        int max = frequency;
        for (int f : burstRequests.values()) {
            if (f > max)
                max = f;
        }
        return max;
    }

    /**
     * Adds a listener that gets notified when the effective frequency changes.
     *
     * @param listener the listener to add
     */
    public synchronized void addFrequencyListener(FrequencyChangeListener listener) {
        if (!frequencyChangeListeners.contains(listener))
            frequencyChangeListeners.add(listener);
    }

    /**
     * Removes a frequency change listener.
     *
     * @param listener the listener to remove
     */
    public synchronized void removeFrequencyListener(FrequencyChangeListener listener) {
        frequencyChangeListeners.remove(listener);
    }

    private void notifyFrequencyChange() {
        int eff = getEffectiveFrequency();
        java.util.List<FrequencyChangeListener> copy;
        synchronized (this) {
            copy = new java.util.ArrayList<>(frequencyChangeListeners);
        }
        for (FrequencyChangeListener l : copy) {
            l.frequencyChanged(eff);
        }
    }
}
