/*
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */

package de.neemann.digital.core.io.gdb;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.ModelEvent;
import de.neemann.digital.core.ModelEventType;
import de.neemann.digital.core.ModelStateObserverTyped;
import de.neemann.digital.core.Node;
import de.neemann.digital.core.NodeException;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.ObservableValues;
import de.neemann.digital.core.element.Element;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.ElementTypeDescription;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.extern.ApplicationOpenOCD;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;

import static de.neemann.digital.core.element.PinInfo.input;

/**
 * GDB JTAG (remote_bitbang) Component
 * Sits in the schematic and toggles single-bit pins based on ASCII
 * characters received from OpenOCD. Automatically launches OpenOCD.
 */
public class GdbServer extends Node implements Element, ModelStateObserverTyped {

    /**
     * The description of the GdbServer element.
     */
    public static final ElementTypeDescription DESCRIPTION
            = new ElementTypeDescription(GdbServer.class, input("TDO"), input("C").setClock())
            .addAttribute(Keys.ROTATE)
            .addAttribute(Keys.LABEL)
            .addAttribute(Keys.OPENOCD_DEBUG_LEVEL)
            .addAttribute(Keys.OPENOCD_CUSTOM_COMMANDS)
            .addAttribute(Keys.GDB_PORT)
            .addAttribute(Keys.GDB_CHEAT_BURST_CLOCK)
            .addAttribute(Keys.GDB_BURST_FREQUENCY);

    private static final int STATE_COMPLETION_TIMEOUT_MS = 100;
    private static final int PROCESS_SHUTDOWN_TIMEOUT_SECONDS = 1;
    private static final int BURST_IDLE_TIMEOUT_MS = 50;

    private final ObservableValue tckOut;
    private final ObservableValue tmsOut;
    private final ObservableValue tdiOut;
    private ObservableValue tdoIn;
    private ObservableValue clockIn;

    private final int openocdDebugLevel;
    private final String openocdCustomCommands;
    private final int gdbPort;
    private final boolean burstClockEnabled;
    private final int burstFrequency;

    private Model model;

    // [Hack: Clock Burst]
    // Temporarily bursts the simulation clock to high speed during active JTAG bitbang operations.
    private final java.util.concurrent.ScheduledExecutorService burstScheduler =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "GdbServer-BurstTimer");
                t.setDaemon(true);
                return t;
            });
    private java.util.concurrent.ScheduledFuture<?> burstReleaseFuture;
    private boolean burstActive = false;
    private final Object burstLock = new Object();

    private boolean lastClock;
    private boolean currentTdo;
    private PinState activeState;

    private boolean latchedTck;
    private boolean latchedTms;
    private boolean latchedTdi;

    private final SynchronousQueue<PinState> pendingState = new SynchronousQueue<>();
    private final SynchronousQueue<Boolean> completedState = new SynchronousQueue<>();

    private volatile ServerSocket serverSocket;
    private volatile Socket activeClient;
    private Thread serverThread;
    private Process openocdProcess;
    private int bitbangPort;
    private volatile boolean shuttingDown = false;

    /**
     * Creates a new GdbServer component.
     *
     * @param attributes the attributes of this element
     */
    public GdbServer(ElementAttributes attributes) {
        super(true);
        tckOut = new ObservableValue("TCK", 1).setPinDescription(DESCRIPTION);
        tmsOut = new ObservableValue("TMS", 1).setPinDescription(DESCRIPTION);
        tdiOut = new ObservableValue("TDI", 1).setPinDescription(DESCRIPTION);
        openocdDebugLevel = attributes.get(Keys.OPENOCD_DEBUG_LEVEL);
        openocdCustomCommands = attributes.get(Keys.OPENOCD_CUSTOM_COMMANDS);
        gdbPort = attributes.get(Keys.GDB_PORT);
        burstClockEnabled = attributes.get(Keys.GDB_CHEAT_BURST_CLOCK);
        burstFrequency = attributes.get(Keys.GDB_BURST_FREQUENCY);
    }

    @Override
    public void setInputs(ObservableValues inputs) throws NodeException {
        tdoIn = inputs.get(0).addObserverToValue(this);
        clockIn = inputs.get(1).addObserverToValue(this);

        if (serverThread == null) {
            try {
                serverSocket = new ServerSocket(0);
                bitbangPort = serverSocket.getLocalPort();
            } catch (IOException e) {
                System.err.println("GdbServer: Failed to start bitbang server: " + e.getMessage());
            }

            serverThread = new Thread(this::runServer, "GdbServer-Server");
            serverThread.setDaemon(true);
            serverThread.start();

            startOpenOCD();
        }
    }

    @Override
    public void init(Model model) throws NodeException {
        this.model = model;
        model.addObserver(this);
    }

    @Override
    public ModelEventType[] getEvents() {
        return new ModelEventType[]{ModelEventType.CLOSED};
    }

    @Override
    public void handleEvent(ModelEvent event) {
        if (event.getType() == ModelEventType.CLOSED)
            close();
    }

    @Override
    public ObservableValues getOutputs() {
        return new ObservableValues(tckOut, tmsOut, tdiOut);
    }

    /**
     * Closes the component, shutting down OpenOCD and the server socket.
     */
    public void close() {
        shuttingDown = true;
        releaseClockBurst();
        burstScheduler.shutdownNow();
        stopOpenOCD();
        closeNetworkResources();

        // Unblock any thread stuck waiting on the queues so it can exit cleanly
        pendingState.offer(new PinState(false, false, false));
        completedState.offer(true);
    }

    /**
     * [Hack: Clock Burst]
     * Triggers or extends a clock burst while GDB/JTAG operations are active.
     */
    void triggerClockBurst() {
        if (!burstClockEnabled || model == null || clockIn == null)
            return;
        synchronized (burstLock) {
            if (burstActive) {
                if (burstReleaseFuture != null) {
                    burstReleaseFuture.cancel(false);
                }
                burstReleaseFuture = burstScheduler.schedule(this::releaseClockBurst, BURST_IDLE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } else {
                if (model.requestClockBurst(clockIn, this, burstFrequency)) {
                    burstActive = true;
                    burstReleaseFuture = burstScheduler.schedule(this::releaseClockBurst, BURST_IDLE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                }
            }
        }
    }

    /**
     * [Hack: Clock Burst]
     * Releases the active clock burst, restoring normal simulation clock speed.
     */
    void releaseClockBurst() {
        synchronized (burstLock) {
            if (burstActive) {
                burstActive = false;
                if (model != null) {
                    model.releaseClockBurst(this);
                }
            }
        }
    }

    boolean isBurstClockEnabled() {
        return burstClockEnabled;
    }

    int getBurstFrequency() {
        return burstFrequency;
    }

    boolean isBurstActive() {
        synchronized (burstLock) {
            return burstActive;
        }
    }

    private void stopOpenOCD() {
        if (openocdProcess == null)
            return;

        openocdProcess.destroy();
        try {
            if (!openocdProcess.waitFor(PROCESS_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                openocdProcess.destroyForcibly();
                openocdProcess.waitFor(PROCESS_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            openocdProcess.destroyForcibly();
        }
    }

    private void closeNetworkResources() {
        closeQuietly(activeClient);

        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }

        if (serverThread != null)
            serverThread.interrupt();
    }

    @Override
    public void readInputs() throws NodeException {
        boolean clock = clockIn.getBool();
        currentTdo = tdoIn.getBool(); // continually track TDO for immediate 'R' responses

        if (!clock && lastClock) // falling edge
            advanceToNextPendingState();

        lastClock = clock;
    }

    private void advanceToNextPendingState() {
        if (activeState != null) {
            signalStateCompleted();
            activeState = null;
        }

        activeState = pendingState.poll();
        if (activeState != null) {
            latchedTck = activeState.tck;
            latchedTms = activeState.tms;
            latchedTdi = activeState.tdi;
        }
    }

    private void signalStateCompleted() {
        try {
            // Use timeout to prevent dropping tokens if threads desync
            if (!completedState.offer(true, STATE_COMPLETION_TIMEOUT_MS, TimeUnit.MILLISECONDS))
                System.err.println("GdbServer: server thread not consuming completed states");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void writeOutputs() throws NodeException {
        // Output latched states.
        tckOut.setValue(latchedTck ? 1 : 0);
        tmsOut.setValue(latchedTms ? 1 : 0);
        tdiOut.setValue(latchedTdi ? 1 : 0);
    }

    private void startOpenOCD() {
        try {
            openocdProcess = new ApplicationOpenOCD().start(buildOpenOcdCommand());
            System.out.println("GdbServer: Launched OpenOCD child process with inline JTAG config.");
        } catch (IOException e) {
            System.err.println("GdbServer: Failed to start OpenOCD: " + e.getMessage());
        }
    }

    List<String> buildOpenOcdCommand() {
        List<String> cmd = new ArrayList<>();
        cmd.add("-c");
        cmd.add("adapter driver remote_bitbang");
        cmd.add("-c");
        cmd.add("remote_bitbang port " + bitbangPort);
        cmd.add("-c");
        cmd.add("remote_bitbang host 127.0.0.1");
        cmd.add("-c");
        cmd.add("adapter speed 10000");
        cmd.add("-c");
        cmd.add("gdb_port " + gdbPort);
        ApplicationOpenOCD.appendCustomCommands(cmd, openocdCustomCommands);
        cmd.add("-c");
        cmd.add("init");
        cmd.add("-d" + openocdDebugLevel);
        return cmd;
    }

    private void runServer() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                if (!acceptAndServeOneClient())
                    break;
            }
        } catch (Exception e) {
            if (!shuttingDown)
                e.printStackTrace();
        } finally {
            System.out.println("GdbServer: Server thread exiting.");
        }
    }

    private boolean acceptAndServeOneClient() {
        try {
            activeClient = serverSocket.accept();
            activeClient.setTcpNoDelay(true);
            System.out.println("GdbServer: OpenOCD connected.");
            return serveClient(activeClient);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            if (shuttingDown || (serverSocket != null && serverSocket.isClosed())) {
                // Expected: we closed the socket ourselves during shutdown
                return false;
            }
            System.err.println("GdbServer: Client disconnected or error.");
            return true;
        } finally {
            closeQuietly(activeClient);
        }
    }

    private boolean serveClient(Socket client) throws IOException, InterruptedException {
        InputStream in = client.getInputStream();
        OutputStream out = client.getOutputStream();

        int c;
        while ((c = in.read()) != -1) {
            if (!handleCommand((char) c, out))
                return false;
        }
        return true;
    }

    private boolean handleCommand(char cmd, OutputStream out) throws IOException, InterruptedException {
        switch (cmd) {
            case 'B': case 'b': case 'r':
                break;
            case '0': case '1': case '2': case '3':
            case '4': case '5': case '6': case '7':
                triggerClockBurst();
                int val = cmd - '0';
                boolean tdi = (val & 1) != 0;
                boolean tms = ((val >> 1) & 1) != 0;
                boolean tck = ((val >> 2) & 1) != 0;

                // Queue state and block until schematic ticks it
                pendingState.put(new PinState(tck, tms, tdi));
                completedState.take();
                triggerClockBurst();
                break;
            case 'R':
                triggerClockBurst();
                // Read TDO asynchronously from last known state
                out.write(currentTdo ? '1' : '0');
                out.flush();
                break;
            case 'Q':
                System.out.println("GdbServer: Quit request.");
                return false;
        }
        return true;
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null)
            return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static final class PinState {
        final boolean tck;
        final boolean tms;
        final boolean tdi;

        PinState(boolean tck, boolean tms, boolean tdi) {
            this.tck = tck;
            this.tms = tms;
            this.tdi = tdi;
        }
    }
}
