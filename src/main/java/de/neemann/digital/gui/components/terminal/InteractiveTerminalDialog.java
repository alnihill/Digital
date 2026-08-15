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
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;

/**
 * The dialog which shows the interactive terminal.
 */
public final class InteractiveTerminalDialog extends JDialog {
    private final JTextArea textArea;
    private final JScrollPane scrollPane;
    private boolean stickToBottom = true;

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

        textArea = new JTextArea(attr.get(Keys.TERM_HEIGHT), attr.get(Keys.TERM_WIDTH));
        textArea.setFont(new Font("monospaced", Font.PLAIN, Screen.getInstance().getFontSize()));
        textArea.setEditable(false);
        textArea.setFocusable(true);
        textArea.setFocusTraversalKeysEnabled(false);
        // Wrap at the character grid, not word boundaries, like a real terminal,
        // and make the text area always track the viewport width so it fills
        // (and re-wraps to) whatever size the dialog is resized to.
        textArea.setLineWrap(true);
        textArea.setWrapStyleWord(false);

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

        scrollPane = new JScrollPane(textArea);
        // Track whether the user is currently following the latest output,
        // so we know whether a resize should keep them pinned to the bottom
        // or leave them wherever they scrolled to.
        scrollPane.getVerticalScrollBar().addAdjustmentListener(e -> stickToBottom = isAtBottom());
        // Shrinking the width forces the wrapped content to take up more
        // lines, which can newly introduce (or grow) a vertical scrollbar.
        // Only re-anchor to the bottom if that's where the user already was;
        // otherwise leave their scroll position alone.
        textArea.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (stickToBottom)
                    scrollToBottom();
            }
        });
        getContentPane().add(scrollPane);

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
                textArea.append("\n");
                break;
            case 8:
                deleteLastChar();
                break;
            case 12:
                textArea.setText("");
                break;
            default:
                textArea.append(String.valueOf(value));
        }
        textArea.setCaretPosition(textArea.getDocument().getLength());
        scrollToBottom();
    }

    private void deleteLastChar() {
        int len = textArea.getDocument().getLength();
        if (len > 0)
            textArea.replaceRange("", len - 1, len);
    }

    private boolean isAtBottom() {
        JScrollBar bar = scrollPane.getVerticalScrollBar();
        return bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum();
    }

    /**
     * Scrolls the view to the latest output. Called when new characters
     * arrive, and from the resize listener only when the user was already
     * following the bottom (see stickToBottom).
     */
    private void scrollToBottom() {
        SwingUtilities.invokeLater(() -> {
            JScrollBar bar = scrollPane.getVerticalScrollBar();
            bar.setValue(bar.getMaximum());
        });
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
