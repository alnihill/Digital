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
import java.nio.file.Files;

import static de.neemann.digital.core.element.PinInfo.input;

/**
 * A component that memory-maps a file from the host filesystem.
 */
public class FileMapper extends Node implements Element {

    /**
     * The file mapper description.
     */
    public static final ElementTypeDescription DESCRIPTION = new ElementTypeDescription(FileMapper.class,
            input("A"),
            input("B"),
            input("Din"),
            input("we"),
            input("re"),
            input("C").setClock())
            .addAttribute(Keys.ROTATE)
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
    private final ObservableValue out;
    private final ObservableValue out2;

    // Internal State
    private boolean lastClock;
    private boolean readEnableVal;

    // MMIO Registers
    private final char[] pathBuffer = new char[256];
    private int status = 0;   // 0=Idle, 1=Success, 2=Not Found, 3=Error
    private int fileSize = 0;
    private byte[] fileData = new byte[0];

    // Address Constants
    private static final long ADDR_CMD    = 0x0100;
    private static final long ADDR_STATUS = 0x0104;
    private static final long ADDR_SIZE   = 0x0108;
    private static final long DATA_WINDOW = 0x1000; // word-addressed: each step of addr = 4 bytes in fileData

    /**
     * Sets the library location/root for relative file paths.
     *
     * @param libraryRoot the library location
     */
    public static void setLibraryRoot(File libraryRoot) {
        FileMapper.libraryRoot = libraryRoot;
    }

    /**
     * Creates a new FileMapper instance.
     *
     * @param attributes the element attributes
     */
    public FileMapper(ElementAttributes attributes) {
        super(true);
        out = new ObservableValue("out", 32).setToHighZ().setPinDescription(DESCRIPTION);
        out2 = new ObservableValue("out2", 32).setToHighZ().setPinDescription(DESCRIPTION);
    }

    @Override
    public void setInputs(ObservableValues inputs) throws NodeException {
        addrIn = inputs.get(0).checkBits(32, this);
        addrIn2 = inputs.get(1).checkBits(32, this);
        dataIn = inputs.get(2).checkBits(32, this);
        we = inputs.get(3).addObserverToValue(this).checkBits(1, this);
        re = inputs.get(4).addObserverToValue(this).checkBits(1, this);
        clock = inputs.get(5).addObserverToValue(this).checkBits(1, this);
    }

    @Override
    public ObservableValues getOutputs() {
        return new ObservableValues(out, out2);
    }

    @Override
    public void readInputs() throws NodeException {
        boolean clockVal = clock.getBool();
        readEnableVal = re.getBool();

        if (clockVal && !lastClock) {
            if (we.getBool()) {
                long addr = addrIn.getValue();
                long data = dataIn.getValue();

                if (addr >= 0 && addr < 256) {
                    pathBuffer[(int) addr] = (char) data;
                } else if (addr == ADDR_CMD) {
                    if (data == 1) {
                        loadFile();
                    } else if (data == 2) {
                        saveFile();
                    }
                } else if (addr >= DATA_WINDOW) {
                    long wordOffset = addr - DATA_WINDOW;
                    long byteOffset = wordOffset * 4;
                    if (byteOffset >= 0 && byteOffset + 3 < fileData.length) {
                        fileData[(int) byteOffset] = (byte) data;
                        fileData[(int) byteOffset + 1] = (byte) (data >> 8);
                        fileData[(int) byteOffset + 2] = (byte) (data >> 16);
                        fileData[(int) byteOffset + 3] = (byte) (data >> 24);
                    }
                }
            }
        }
        lastClock = clockVal;
    }

    @Override
    public void writeOutputs() throws NodeException {
        if (readEnableVal) {
            out.setValue(readAt(addrIn.getValue()));
            out2.setValue(readAt(addrIn2.getValue()));
        } else {
            out.setToHighZ();
            out2.setToHighZ();
        }
    }

    /**
     * Resolves the value visible at the given address, shared by both
     * read ports (out/A and out2/B).
     *
     * @param addr the address to read
     * @return the value at that address
     */
    private int readAt(long addr) {
        if (addr >= 0 && addr < 256) {
            return pathBuffer[(int) addr];
        } else if (addr == ADDR_STATUS) {
            return status;
        } else if (addr == ADDR_SIZE) {
            return fileSize;
        } else if (addr >= DATA_WINDOW) {
            long byteOffset = (addr & ~3L) - DATA_WINDOW;
            if (byteOffset >= 0 && byteOffset + 3 < fileData.length) {
                System.out.printf("Reading: 0x%X\n", addr);
                int data = ((fileData[(int) byteOffset + 3]) << 24) | ((fileData[(int) byteOffset + 2] & 0xFF) << 16) | ((fileData[(int) byteOffset + 1] & 0xFF) << 8) | (fileData[(int) byteOffset] & 0xFF);
                System.out.printf("Byte 0: 0x%X\n", fileData[(int) byteOffset] & 0xFF);
                System.out.printf("Data: 0x%X\n", data);

                System.out.println("HEXDUMP:");
                System.out.println(java.util.HexFormat.of().formatHex(fileData, 0, 64));

                System.out.println("---");
                return data;
            } else {
                return 0;
            }
        } else {
            return 0;
        }
    }

    /**
     * Resolves the path from the string buffer.
     */
    private File getResolvedFile() {
        int len = 0;
        while (len < pathBuffer.length && pathBuffer[len] != 0) {
            len++;
        }
        String pathString = new String(pathBuffer, 0, len);
        return libraryRoot.toPath().resolve(pathString).toFile();
    }

    /**
     * Loads the file from the filesystem into the byte array.
     */
    private void loadFile() {
        try {
            File f = getResolvedFile();
            if (f.exists() && f.isFile()) {
                fileData = Files.readAllBytes(f.toPath());
                fileSize = fileData.length;
                status = 1; // Success
            } else {
                fileData = new byte[0];
                fileSize = 0;
                status = 2; // Not Found
            }
        } catch (IOException e) {
            fileData = new byte[0];
            fileSize = 0;
            status = 3; // IO Error
            System.err.println("FileMapper Load Error: " + e.getMessage());
        }
    }

    /**
     * Saves the current byte array back to the filesystem.
     */
    private void saveFile() {
        try {
            File f = getResolvedFile();
            Files.write(f.toPath(), fileData);
            status = 1; // Success
        } catch (IOException e) {
            status = 3; // IO Error
            System.err.println("FileMapper Save Error: " + e.getMessage());
        }
    }
}
