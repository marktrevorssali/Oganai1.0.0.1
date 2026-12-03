package org.oganai.ui;

// Select CLI mode when --cli is passed; otherwise create the Swing interface on its
// event-dispatch thread. Startup exceptions are shown in an error dialog.
public final class Launcher {
    public static void main(String[] a) {
        if (a.length>0&&a[0].equals("--cli")) {
            org.oganai.cli.Main.main(java.util.Arrays.copyOfRange(a, 1, a.length));
            return;
        }
        javax.swing.SwingUtilities.invokeLater(()-> {
            try {
                new DesktopApp().show();
            } catch (Exception e) {
                javax.swing.JOptionPane.showMessageDialog(null, e.getMessage(), "Oganai", javax.swing.JOptionPane.ERROR_MESSAGE);
            }
        });
    }
}
