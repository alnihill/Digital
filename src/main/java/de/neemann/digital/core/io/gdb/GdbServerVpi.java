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
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;

import static de.neemann.digital.core.element.PinInfo.input;

/**
 * GDB JTAG VPI Component
 * Sits in the schematic and drives whole TMS/scan words at once, based on
 * OpenOCD's jtag_vpi protocol. Automatically launches OpenOCD.
 * Unlike GdbServer (remote_bitbang), transfers are handed to the circuit as
 * whole parallel words over a REQ/ACK handshake instead of being shifted in
 * one bit per clock edge. Why? Because normal JTAG can be super slow in the
 * sim at speeds like 5 kHz.
 */
public class GdbServerVpi extends Node implements Element, ModelStateObserverTyped {

    /**
     * The description of the GdbServerVpi element.
     */
    public static final ElementTypeDescription DESCRIPTION
            = new ElementTypeDescription(GdbServerVpi.class,
            input("TDO"), input("ACK"), input("C").setClock())
            .addAttribute(Keys.ROTATE)
            .addAttribute(Keys.LABEL)
            .addAttribute(Keys.OPENOCD_DEBUG_LEVEL)
            .addAttribute(Keys.OPENOCD_CUSTOM_COMMANDS)
            .addAttribute(Keys.GDB_PORT)
            .addAttribute(Keys.JTAG_VPI_WORD_WIDTH)
            .addAttribute(Keys.GDB_CHEAT_BURST_CLOCK)
            .addAttribute(Keys.GDB_BURST_FREQUENCY);

    private static final int STATE_COMPLETION_TIMEOUT_MS = 100;
    private static final int PROCESS_SHUTDOWN_TIMEOUT_SECONDS = 1;
    private static final int BURST_IDLE_TIMEOUT_MS = 50;
    private static final int XFER_MAX_BYTES = 512;
    private static final int OFFSET_CMD = 0;
    private static final int OFFSET_BUFFER_OUT = OFFSET_CMD + 4;
    private static final int OFFSET_BUFFER_IN = OFFSET_BUFFER_OUT + XFER_MAX_BYTES;
    private static final int OFFSET_LENGTH = OFFSET_BUFFER_IN + XFER_MAX_BYTES;
    private static final int OFFSET_NB_BITS = OFFSET_LENGTH + 4;
    private static final int VPI_CMD_SIZE = OFFSET_NB_BITS + 4;

    private static final int CMD_RESET = 0;
    private static final int CMD_TMS_SEQ = 1;
    private static final int CMD_SCAN_CHAIN = 2;
    private static final int CMD_SCAN_CHAIN_FLIP_TMS = 3;
    private static final int CMD_STOP_SIMU = 4;

    private static final int MAX_WORD_WIDTH = 64;
    private static final int NBITS_PIN_WIDTH = 8;
    private static final int CMD_PIN_WIDTH = 3;

    private final ObservableValue reqOut;
    private final ObservableValue cmdOut;
    private final ObservableValue nbitsOut;
    private final ObservableValue tmsDataOut;
    private final ObservableValue tdiDataOut;
    private ObservableValue tdoDataIn;
    private ObservableValue ackIn;
    private ObservableValue clockIn;

    private final int openocdDebugLevel;
    private final String openocdCustomCommands;
    private final int gdbPort;
    private final int wordWidth;
    private final boolean burstClockEnabled;
    private final int burstFrequency;

    private Model model;

    // [Hack: Clock Burst]
    // Temporarily bursts the simulation clock to high speed during active VPI operations.
    private final java.util.concurrent.ScheduledExecutorService burstScheduler =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "GdbServerVpi-BurstTimer");
                t.setDaemon(true);
                return t;
            });
    private java.util.concurrent.ScheduledFuture<?> burstReleaseFuture;
    private boolean burstActive = false;
    private final Object burstLock = new Object();

    private boolean lastClock;
    private boolean lastAck;
    private VpiOp activeOp;

    private boolean latchedReq;
    private int latchedCmd;
    private int latchedNbits;
    private long latchedTmsData;
    private long latchedTdiData;

    private final SynchronousQueue<VpiOp> pendingOps = new SynchronousQueue<>();
    private final SynchronousQueue<VpiResult> completedOps = new SynchronousQueue<>();

    private volatile ServerSocket serverSocket;
    private volatile Socket activeClient;
    private Thread serverThread;
    private Process openocdProcess;
    private int vpiPort;
    private volatile boolean shuttingDown = false;

    /**
     * Creates a new GdbServerVpi component.
     *
     * @param attributes the attributes of this element
     */
    public GdbServerVpi(ElementAttributes attributes) {
        super(true);
        reqOut = new ObservableValue("REQ", 1).setPinDescription(DESCRIPTION);
        cmdOut = new ObservableValue("CMD", CMD_PIN_WIDTH).setPinDescription(DESCRIPTION);
        nbitsOut = new ObservableValue("NBITS", NBITS_PIN_WIDTH).setPinDescription(DESCRIPTION);

        int w = attributes.get(Keys.JTAG_VPI_WORD_WIDTH);
        if (w < 1) {
            System.err.println("GdbServerVpi: word width must be at least 1, using 1.");
            w = 1;
        } else if (w > MAX_WORD_WIDTH) {
            System.err.println("GdbServerVpi: word width limited to " + MAX_WORD_WIDTH + " bits, clamping.");
            w = MAX_WORD_WIDTH;
        }
        wordWidth = w;

        tmsDataOut = new ObservableValue("TMS", wordWidth).setPinDescription(DESCRIPTION);
        tdiDataOut = new ObservableValue("TDI", wordWidth).setPinDescription(DESCRIPTION);

        openocdDebugLevel = attributes.get(Keys.OPENOCD_DEBUG_LEVEL);
        openocdCustomCommands = attributes.get(Keys.OPENOCD_CUSTOM_COMMANDS);
        gdbPort = attributes.get(Keys.GDB_PORT);
        burstClockEnabled = attributes.get(Keys.GDB_CHEAT_BURST_CLOCK);
        burstFrequency = attributes.get(Keys.GDB_BURST_FREQUENCY);
    }

    @Override
    public void setInputs(ObservableValues inputs) throws NodeException {
        tdoDataIn = inputs.get(0).addObserverToValue(this);
        ackIn = inputs.get(1).addObserverToValue(this);
        clockIn = inputs.get(2).addObserverToValue(this);

        if (serverThread == null) {
            try {
                serverSocket = new ServerSocket(0);
                vpiPort = serverSocket.getLocalPort();
            } catch (IOException e) {
                System.err.println("GdbServerVpi: Failed to start VPI server: " + e.getMessage());
            }

            serverThread = new Thread(this::runServer, "GdbServerVpi-Server");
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
        return new ObservableValues(reqOut, cmdOut, nbitsOut, tmsDataOut, tdiDataOut);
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
        pendingOps.offer(new VpiOp(CMD_STOP_SIMU, 0, 0, 0));
        completedOps.offer(new VpiResult(0));
    }

    /**
     * [Hack: Clock Burst]
     * Triggers or extends a clock burst while GDB/JTAG VPI operations are active.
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
        boolean ack = ackIn.getBool();

        if (ack && !lastAck) // rising edge: circuit has consumed the current request
            completeActiveOp();

        if (!clock && lastClock) // falling edge: chance to notice newly queued network requests
            tryStartNextOp();

        lastClock = clock;
        lastAck = ack;
    }

    private void completeActiveOp() {
        if (activeOp != null) {
            long tdoData = tdoDataIn.getValue();
            signalOpCompleted(new VpiResult(tdoData));
            activeOp = null;
            latchedReq = false;
        }
    }

    private void tryStartNextOp() {
        if (activeOp != null)
            return;

        if (lastAck)
            return;

        activeOp = pendingOps.poll();
        if (activeOp != null) {
            latchedReq = true;
            latchedCmd = activeOp.cmd;
            latchedNbits = activeOp.nbits;
            latchedTmsData = activeOp.tmsData;
            latchedTdiData = activeOp.tdiData;
        } else {
            latchedReq = false;
        }
    }

    private void signalOpCompleted(VpiResult result) {
        try {
            if (!completedOps.offer(result, STATE_COMPLETION_TIMEOUT_MS, TimeUnit.MILLISECONDS))
                System.err.println("GdbServerVpi: network thread not consuming completed operations");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void writeOutputs() throws NodeException {
        reqOut.setValue(latchedReq ? 1 : 0);
        cmdOut.setValue(latchedCmd);
        nbitsOut.setValue(latchedNbits);
        tmsDataOut.setValue(latchedTmsData);
        tdiDataOut.setValue(latchedTdiData);
    }

    private void startOpenOCD() {
        try {
            openocdProcess = new ApplicationOpenOCD().start(buildOpenOcdCommand());
            System.out.println("GdbServerVpi: Launched OpenOCD child process with inline jtag_vpi config.");
        } catch (IOException e) {
            System.err.println("GdbServerVpi: Failed to start OpenOCD: " + e.getMessage());
        }
    }

    List<String> buildOpenOcdCommand() {
        List<String> cmd = new ArrayList<>();
        cmd.add("-c");
        cmd.add("adapter driver jtag_vpi");
        cmd.add("-c");
        cmd.add("jtag_vpi set_port " + vpiPort);
        cmd.add("-c");
        cmd.add("jtag_vpi set_address 127.0.0.1");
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
            System.out.println("GdbServerVpi: Server thread exiting.");
        }
    }

    private boolean acceptAndServeOneClient() {
        try {
            activeClient = serverSocket.accept();
            activeClient.setTcpNoDelay(true);
            System.out.println("GdbServerVpi: OpenOCD connected.");
            return serveClient(activeClient);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            if (shuttingDown || (serverSocket != null && serverSocket.isClosed())) {
                return false;
            }
            System.err.println("GdbServerVpi: Client disconnected or error.");
            return true;
        } finally {
            closeQuietly(activeClient);
        }
    }

    private boolean serveClient(Socket client) throws IOException, InterruptedException {
        InputStream in = client.getInputStream();
        OutputStream out = client.getOutputStream();

        byte[] header = new byte[VPI_CMD_SIZE];
        while (readFully(in, header)) {
            if (!handleVpiCommand(header, out))
                return false;
        }
        return true;
    }

    private boolean handleVpiCommand(byte[] header, OutputStream out) throws IOException, InterruptedException {
        int cmd = readInt32LE(header, OFFSET_CMD);
        int length = readInt32LE(header, OFFSET_LENGTH);
        int nbBits = readInt32LE(header, OFFSET_NB_BITS);

        if (nbBits < 0 || nbBits > XFER_MAX_BYTES * 8) {
            System.err.println("GdbServerVpi: ignoring command with invalid nb_bits=" + nbBits);
            return true;
        }

        byte[] bufferOut;
        byte[] bufferIn;
        switch (cmd) {
            case CMD_RESET:
                triggerClockBurst();
                submitOpAndAwait(CMD_RESET, 0, 0, 0);
                triggerClockBurst();
                break;
            case CMD_TMS_SEQ:
                triggerClockBurst();
                bufferOut = Arrays.copyOfRange(header, OFFSET_BUFFER_OUT, OFFSET_BUFFER_OUT + XFER_MAX_BYTES);
                processChunkedOp(CMD_TMS_SEQ, nbBits, bufferOut, null);
                triggerClockBurst();
                break;
            case CMD_SCAN_CHAIN:
            case CMD_SCAN_CHAIN_FLIP_TMS:
                triggerClockBurst();
                bufferOut = Arrays.copyOfRange(header, OFFSET_BUFFER_OUT, OFFSET_BUFFER_OUT + XFER_MAX_BYTES);
                bufferIn = new byte[XFER_MAX_BYTES];
                processChunkedOp(cmd, nbBits, bufferOut, bufferIn);
                sendVpiReply(out, cmd, length, nbBits, bufferIn);
                triggerClockBurst();
                break;
            case CMD_STOP_SIMU:
                triggerClockBurst();
                submitOpAndAwait(CMD_STOP_SIMU, 0, 0, 0);
                System.out.println("GdbServerVpi: received CMD_STOP_SIMU.");
                break;
            default:
                System.err.println("GdbServerVpi: unknown VPI command " + cmd);
        }
        return true;
    }

    private void processChunkedOp(int cmd, int nbBits, byte[] sourceBuffer, byte[] replyBuffer)
            throws InterruptedException {
        int consumed = 0;
        int remaining = nbBits;
        while (remaining > 0) {
            triggerClockBurst();
            int chunkBits = Math.min(remaining, wordWidth);
            boolean isLastChunk = chunkBits == remaining;

            int opCmd = cmd;
            if (cmd == CMD_SCAN_CHAIN_FLIP_TMS && !isLastChunk)
                opCmd = CMD_SCAN_CHAIN; // only the truly last bit of the whole scan flips TMS

            long word = bitsToLong(sourceBuffer, consumed, chunkBits);
            long tmsData = (cmd == CMD_TMS_SEQ) ? word : 0;
            long tdiData = (cmd == CMD_TMS_SEQ) ? 0 : word;

            VpiResult result = submitOpAndAwait(opCmd, chunkBits, tmsData, tdiData);
            triggerClockBurst();

            if (replyBuffer != null)
                longToBits(replyBuffer, consumed, result.tdoData, chunkBits);

            consumed += chunkBits;
            remaining -= chunkBits;
        }
    }

    private VpiResult submitOpAndAwait(int cmd, int nbits, long tmsData, long tdiData) throws InterruptedException {
        pendingOps.put(new VpiOp(cmd, nbits, tmsData, tdiData));
        return completedOps.take();
    }

    private void sendVpiReply(OutputStream out, int cmd, int length, int nbBits, byte[] bufferIn) throws IOException {
        byte[] reply = new byte[VPI_CMD_SIZE];
        writeInt32LE(reply, OFFSET_CMD, cmd);
        System.arraycopy(bufferIn, 0, reply, OFFSET_BUFFER_IN, XFER_MAX_BYTES);
        writeInt32LE(reply, OFFSET_LENGTH, length);
        writeInt32LE(reply, OFFSET_NB_BITS, nbBits);
        out.write(reply);
        out.flush();
    }

    private static boolean readFully(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) {
                if (total == 0)
                    return false;
                throw new IOException("GdbServerVpi: connection closed mid-message");
            }
            total += n;
        }
        return true;
    }

    private static int readInt32LE(byte[] buf, int offset) {
        return (buf[offset] & 0xff)
                | ((buf[offset + 1] & 0xff) << 8)
                | ((buf[offset + 2] & 0xff) << 16)
                | ((buf[offset + 3] & 0xff) << 24);
    }

    private static void writeInt32LE(byte[] buf, int offset, int value) {
        buf[offset] = (byte) value;
        buf[offset + 1] = (byte) (value >>> 8);
        buf[offset + 2] = (byte) (value >>> 16);
        buf[offset + 3] = (byte) (value >>> 24);
    }

    private static long bitsToLong(byte[] buf, int bitOffset, int nBits) {
        long value = 0;
        for (int i = 0; i < nBits; i++) {
            int globalBit = bitOffset + i;
            int byteIdx = globalBit >>> 3;
            int bitIdx = globalBit & 7;
            if (((buf[byteIdx] >> bitIdx) & 1) != 0)
                value |= (1L << i);
        }
        return value;
    }

    private static void longToBits(byte[] buf, int bitOffset, long value, int nBits) {
        for (int i = 0; i < nBits; i++) {
            int globalBit = bitOffset + i;
            int byteIdx = globalBit >>> 3;
            int bitIdx = globalBit & 7;
            if (((value >>> i) & 1) != 0)
                buf[byteIdx] |= (byte) (1 << bitIdx);
            else
                buf[byteIdx] &= (byte) ~(1 << bitIdx);
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null)
            return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static final class VpiOp {
        final int cmd;
        final int nbits;
        final long tmsData;
        final long tdiData;

        VpiOp(int cmd, int nbits, long tmsData, long tdiData) {
            this.cmd = cmd;
            this.nbits = nbits;
            this.tmsData = tmsData;
            this.tdiData = tdiData;
        }
    }

    private static final class VpiResult {
        final long tdoData;

        VpiResult(long tdoData) {
            this.tdoData = tdoData;
        }
    }
}
