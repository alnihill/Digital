/*
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.core.io;

import de.neemann.digital.core.Node;
import de.neemann.digital.core.NodeException;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.ObservableValues;
import de.neemann.digital.core.element.Element;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.ElementTypeDescription;
import de.neemann.digital.core.element.Keys;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static de.neemann.digital.core.element.PinInfo.input;

/**
 * A component that memory-maps one or more files from the host filesystem.
 * Each file is addressed through a numeric "handle": write the desired
 * handle number to the handle register to select which file subsequent
 * commands, status reads and data-window accesses apply to.
 */
public class FileMapper extends Node implements Element {

    /**
     * The description.
     */
    public static final ElementTypeDescription DESCRIPTION = new ElementTypeDescription(FileMapper.class,
            input("A"),
            input("B"),
            input("Din"),
            input("we"),
            input("re"),
            input("C").setClock())
            .addAttribute(Keys.ROTATE)
            .addAttribute(Keys.BITS)
            .addAttribute(Keys.LABEL);

    // Root
    private static File libraryRoot;

    // Component Pins
    private ObservableValue addrIn;
    private ObservableValue addrIn2;
    private ObservableValue dataIn;
    private ObservableValue we;
    private ObservableValue re;
    private ObservableValue clock;
    private final ObservableValue out1;
    private final ObservableValue out2;

    private final int bytesPerWord;

    // Internal State
    private boolean lastClock;
    private boolean readEnableVal;

    // MMIO Registers
    private final byte[] pathBuffer = new byte[256];
    private int currentHandle = 0;
    private final Map<Integer, FileSlot> slots = new HashMap<>();

    // Address Constants
    private final long addrCmd;
    private final long addrStatus;
    private final long addrSize;
    private final long addrHandle;
    private static final long DATA_WINDOW = 0x1000;

    // Standard Command Constants
    private static final int CMD_OPEN_READ   = 1; // Read-only. Fails if missing.
    private static final int CMD_OPEN_WRITE  = 2; // Write. Empties buffer / creates new.
    private static final int CMD_OPEN_RW     = 3; // Read/Write. Loads existing, creates if missing.
    private static final int CMD_SAVE        = 4; // Flushes buffer to disk.

    /**
     * Per-handle file state: the data buffer, the last operation's status,
     * and a flag marking whether the buffer is allowed to be saved.
     */
    private static final class FileSlot {
        private byte[] data = new byte[0];
        private int status = 0; // 0=Idle, 1=Success, 2=Not Found, 3=Error
        private boolean writable = false;
        private boolean isRam = false;
        private String path = "";
    }

    /**
     * Sets the root of the library so that relative paths work.
     * @param libraryRoot the root for relative paths
     */
    public static void setLibraryRoot(File libraryRoot) {
        FileMapper.libraryRoot = libraryRoot;
    }

    /**
     * Constructs the component!
     * @param attributes the element attributes!
     */
    public FileMapper(ElementAttributes attributes) {
        super(true);
        int bits = attributes.get(Keys.BITS);
        bytesPerWord = Math.max(1, (bits + 7) / 8);
        out1 = new ObservableValue("out1", bits).setToHighZ().setPinDescription(DESCRIPTION);
        out2 = new ObservableValue("out2", bits).setToHighZ().setPinDescription(DESCRIPTION);

        addrCmd = 0x0100;
        addrStatus = addrCmd + bytesPerWord;
        addrSize = addrStatus + bytesPerWord;
        addrHandle = addrSize + bytesPerWord;
    }

    @Override
    public void setInputs(ObservableValues inputs) throws NodeException {
        addrIn = inputs.get(0).addObserverToValue(this).checkBits(32, this);
        addrIn2 = inputs.get(1).addObserverToValue(this).checkBits(32, this);
        dataIn = inputs.get(2).checkBits(32, this);
        we = inputs.get(3).addObserverToValue(this).checkBits(1, this);
        re = inputs.get(4).addObserverToValue(this).checkBits(1, this);
        clock = inputs.get(5).addObserverToValue(this).checkBits(1, this);
    }

    @Override
    public ObservableValues getOutputs() {
        return new ObservableValues(out1, out2);
    }

    private long maskToWord(long value) {
        if (bytesPerWord >= 8) return value;
        return value & ((1L << (8 * bytesPerWord)) - 1);
    }

    private FileSlot slotFor(int handle) {
        return slots.computeIfAbsent(handle, h -> new FileSlot());
    }

    private void writeWord(byte[] buffer, int offset, long data) {
        if (offset < 0) return;
        for (int i = 0; i < bytesPerWord; i++) {
            if (offset + i < buffer.length) {
                buffer[offset + i] = (byte) (data >> (8 * i));
            }
        }
    }

    private int readWord(byte[] buffer, int offset) {
        if (offset < 0) return 0;
        int data = 0;
        for (int i = 0; i < bytesPerWord; i++) {
            if (offset + i < buffer.length) {
                data |= (buffer[offset + i] & 0xFF) << (8 * i);
            }
        }
        return data;
    }

    @Override
    public void readInputs() throws NodeException {
        boolean clockVal = clock.getBool();
        readEnableVal = re.getBool();

        if (clockVal && !lastClock && we.getBool()) {
            long rawAddr = addrIn.getValue() * bytesPerWord;
            long data = dataIn.getValue();

            if (rawAddr >= 0 && rawAddr < pathBuffer.length) {
                writeWord(pathBuffer, (int) rawAddr, data);
            } else if (rawAddr == addrHandle) {
                currentHandle = (int) maskToWord(data);
            } else if (rawAddr == addrCmd) {
                executeCommand((int) maskToWord(data));
            } else if (rawAddr == addrSize) {
                FileSlot slot = slotFor(currentHandle);
                if (slot.writable) {
                    int newSize = Math.max(0, (int) maskToWord(data));
                    slot.data = Arrays.copyOf(slot.data, newSize);
                }
            } else if (rawAddr >= DATA_WINDOW) {
                FileSlot slot = slotFor(currentHandle);
                int byteOffset = (int) (rawAddr - DATA_WINDOW);
                if (slot.writable) {
                    if (byteOffset + bytesPerWord > slot.data.length) {
                        slot.data = Arrays.copyOf(slot.data, byteOffset + bytesPerWord);
                    }
                    writeWord(slot.data, byteOffset, data);
                }
            }
        }
        lastClock = clockVal;
    }

    @Override
    public void writeOutputs() throws NodeException {
        if (readEnableVal) {
            out1.setValue(readAt(addrIn.getValue()));
            out2.setValue(readAt(addrIn2.getValue()));
        } else {
            out1.setToHighZ();
            out2.setToHighZ();
        }
    }

    private int readAt(long addr) {
        long rawAddr = addr * bytesPerWord;
        if (rawAddr >= 0 && rawAddr < pathBuffer.length) {
            return readWord(pathBuffer, (int) rawAddr);
        } else if (rawAddr == addrHandle) {
            return (int) maskToWord(currentHandle);
        } else if (rawAddr == addrStatus) {
            return (int) maskToWord(slotFor(currentHandle).status);
        } else if (rawAddr == addrSize) {
            return (int) maskToWord(slotFor(currentHandle).data.length);
        } else if (rawAddr >= DATA_WINDOW) {
            int byteOffset = (int) (rawAddr - DATA_WINDOW);
            return readWord(slotFor(currentHandle).data, byteOffset);
        }
        return 0;
    }

    private String getPathString() {
        int len = 0;
        while (len < pathBuffer.length && pathBuffer[len] != 0) {
            len++;
        }
        return new String(pathBuffer, 0, len, StandardCharsets.ISO_8859_1).trim();
    }

    private File getResolvedFile(String pathString) {
        if (libraryRoot != null) {
            return libraryRoot.toPath().resolve(pathString).toFile();
        } else {
            return new File(pathString);
        }
    }

    private void executeCommand(int cmd) {
        FileSlot slot = slotFor(currentHandle);
        String path = getPathString();

        switch (cmd) {
            case CMD_OPEN_READ:
                if (path.isEmpty()) {
                    slot.data = new byte[0];
                    slot.writable = false;
                    slot.isRam = true;
                    slot.path = "";
                    slot.status = 1; // Success
                } else {
                    slot.path = path;
                    slot.isRam = false;
                    loadFromDisk(slot, path, false, false);
                }
                break;
            case CMD_OPEN_WRITE:
                if (path.isEmpty()) {
                    slot.data = new byte[0];
                    slot.writable = true;
                    slot.isRam = true;
                    slot.path = "";
                    slot.status = 1; // Success
                } else {
                    slot.data = new byte[0];
                    slot.writable = true;
                    slot.isRam = false;
                    slot.path = path;
                    slot.status = 1; // Success
                }
                break;
            case CMD_OPEN_RW:
                if (path.isEmpty()) {
                    slot.data = new byte[0];
                    slot.writable = true;
                    slot.isRam = true;
                    slot.path = "";
                    slot.status = 1; // Success
                } else {
                    slot.path = path;
                    slot.isRam = false;
                    loadFromDisk(slot, path, true, true);
                }
                break;
            case CMD_SAVE:
                if (!slot.writable) {
                    slot.status = 3; // Error - not writable
                } else if (!path.isEmpty()) {
                    slot.path = path;
                    slot.isRam = false;
                    saveToDisk(slot, slot.path);
                } else if (!slot.path.isEmpty()) {
                    saveToDisk(slot, slot.path);
                } else if (slot.isRam || slot.path.isEmpty()) {
                    slot.status = 1; // Success (no-op for RAM)
                } else {
                    slot.status = 3;
                }
                break;
            default:
                slot.status = 3; // Unknown Command Error
                break;
        }
    }

    private void loadFromDisk(FileSlot slot, String pathString, boolean writable, boolean createIfMissing) {
        try {
            File f = getResolvedFile(pathString);
            if (f.exists() && f.isFile()) {
                slot.data = Files.readAllBytes(f.toPath());
                slot.writable = writable;
                slot.status = 1; // Success
            } else if (createIfMissing) {
                slot.data = new byte[0];
                slot.writable = writable;
                slot.status = 1; // Success (Virtually created in memory)
            } else {
                slot.data = new byte[0];
                slot.writable = writable;
                slot.status = 2; // Not Found
            }
        } catch (IOException e) {
            slot.data = new byte[0];
            slot.writable = false;
            slot.status = 3; // Error
            System.err.println("FileMapper Load Error: " + e.getMessage());
        }
    }

    private void saveToDisk(FileSlot slot, String pathString) {
        if (!slot.writable) {
            slot.status = 3; // Error - handle wasn't opened for writing
            return;
        }
        try {
            File f = getResolvedFile(pathString);
            Files.write(f.toPath(), slot.data);
            slot.status = 1; // Success
        } catch (IOException e) {
            slot.status = 3; // IO Error
            System.err.println("FileMapper Save Error: " + e.getMessage());
        }
    }
}
