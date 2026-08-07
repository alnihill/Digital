/*
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */

package de.neemann.digital.gui.components.terminal;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.gui.components.CircuitComponent;
import de.neemann.digital.lang.Lang;
import de.neemann.gui.Screen;
import de.neemann.gui.ToolTipAction;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;

/**
 * The dialog which shows the interactive terminal.
 */
public final class InteractiveTerminalDialog extends JDialog {
    private final JTextArea textArea;
    private final int width;
    private int pos;

    // Keyboard buffer
    private final Object textLock = new Object();
    private String keyBuffer = "";
    private final InteractiveTerminal node;

    static InteractiveTerminalInterface getTerminal(Model model, ElementAttributes attr, InteractiveTerminal node) {
        return new MyTerminal(model, attr, node);
    }

    private static String getDialogTitle(ElementAttributes attr) {
        String t = attr.getLabel();
        if (t.length() > 0) return t;
        return "Interactive Terminal";
    }

    private InteractiveTerminalDialog(JFrame parent, ElementAttributes attr, InteractiveTerminal node) {
        super(parent, getDialogTitle(attr), false);
        this.node = node;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        width = attr.get(Keys.TERM_WIDTH);
        textArea = new JTextArea(attr.get(Keys.TERM_HEIGHT), width);
        textArea.setFont(new Font("monospaced", Font.PLAIN, Screen.getInstance().getFontSize()));
        textArea.setEditable(false);
        textArea.setFocusable(true);
        textArea.setFocusTraversalKeysEnabled(false);

        // Attach key listener directly to the terminal's text area
        textArea.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                appendCharToBuffer(e.getKeyChar());
            }

            @Override
            public void keyPressed(KeyEvent e) {
                switch (e.getKeyCode()) {
                    case KeyEvent.VK_UP: appendCharToBuffer((char) 17); break;
                    case KeyEvent.VK_DOWN: appendCharToBuffer((char) 18); break;
                    case KeyEvent.VK_LEFT: appendCharToBuffer((char) 19); break;
                    case KeyEvent.VK_RIGHT: appendCharToBuffer((char) 20); break;
                }
            }
        });

        getContentPane().add(new JScrollPane(textArea));

        // Setup Toolbar
        JToolBar toolBar = new JToolBar();
        toolBar.add(new ToolTipAction(Lang.get("menu_terminalDelete"), CircuitComponent.ICON_DELETE) {
            @Override
            public void actionPerformed(ActionEvent e) {
                textArea.setText("");
                synchronized(textLock) {
                    keyBuffer = "";
                }
            }
        }.setToolTip(Lang.get("menu_terminalDelete_tt")).createJButtonNoText());

        ToolTipAction copyAction = new ToolTipAction(Lang.get("menu_copy"), CircuitComponent.ICON_COPY) {
            @Override
            public void actionPerformed(ActionEvent e) {
                final Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
                clipboard.setContents(new StringSelection(textArea.getText()), null);
            }
        }.setToolTip(Lang.get("menu_copy_tt")).setAcceleratorCTRLplus('C');

        toolBar.add(copyAction.createJButtonNoText());
        copyAction.enableAcceleratorIn(textArea);
        getContentPane().add(toolBar, BorderLayout.NORTH);

        pack();
        setLocationRelativeTo(parent);
        setVisible(true);
    }

    private void appendCharToBuffer(char c) {
        synchronized (textLock) {
            keyBuffer += c;
        }
        // Force the simulator to re-evaluate the component so 'av' goes high immediately
        node.getModel().modify(node::hasChanged);
    }

    private void addCharToScreen(char value) {
        switch (value) {
            case 13:
            case 10:
                pos = 0;
                textArea.append("\n");
                break;
            case 8:
                CharDeleter cd = new CharDeleter(textArea.getText(), pos).delete();
                textArea.setText(cd.getText());
                pos = cd.getPos();
                break;
            case 12:
                pos = 0;
                textArea.setText("");
                break;
            default:
                textArea.append("" + value);
                pos++;
                if (pos == width) {
                    pos = 0;
                    textArea.append("\n");
                }
        }
    }

    private static final class MyTerminal implements InteractiveTerminalInterface {
        private final Model model;
        private final ElementAttributes attr;
        private final InteractiveTerminal node;
        private InteractiveTerminalDialog terminalDialog;

        private MyTerminal(Model model, ElementAttributes attr, InteractiveTerminal node) {
            this.model = model;
            this.attr = attr;
            this.node = node;
        }

        @Override
        public void addChar(char value) {
            SwingUtilities.invokeLater(() -> {
                ensureDialog();
                terminalDialog.addCharToScreen(value);
            });
        }

        @Override
        public int getChar() {
            if (terminalDialog == null) return 0;
            synchronized (terminalDialog.textLock) {
                if (terminalDialog.keyBuffer.length() == 0)
                    return 0;
                else
                    return terminalDialog.keyBuffer.charAt(0);
            }
        }

        @Override
        public void deleteFirstChar() {
            if (terminalDialog == null) return;
            synchronized (terminalDialog.textLock) {
                if (terminalDialog.keyBuffer.length() > 0) {
                    terminalDialog.keyBuffer = terminalDialog.keyBuffer.substring(1);
                }
            }
        }

        private void ensureDialog() {
            if (terminalDialog == null || !terminalDialog.isVisible()) {
                terminalDialog = new InteractiveTerminalDialog(model.getWindowPosManager().getMainFrame(), attr, node);
                model.getWindowPosManager().register("inter_terminal_" + attr.getLabel(), terminalDialog);
            }
        }
    }
}
